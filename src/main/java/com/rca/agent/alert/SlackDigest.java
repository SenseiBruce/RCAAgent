package com.rca.agent.alert;

import com.rca.agent.config.RcaProperties;
import com.rca.agent.config.RcaProperties.SlackProperties;
import com.rca.agent.history.AnalysisHistoryService;
import com.rca.agent.history.IncidentTrends;
import com.rca.agent.history.IncidentTrends.DayCount;
import com.rca.agent.history.IncidentTrends.HotFile;
import com.rca.agent.history.IncidentTrends.RecurringIncident;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.stereotype.Component;

/**
 * A digest of the past week's incidents: how many, by severity and source, incidents that keep
 * coming back and files that keep coming up. It is posted on {@code SLACK_DIGEST_CRON} to Slack
 * when {@code SLACK_WEBHOOK_URL} is set and to Microsoft Teams, as an Adaptive Card, when {@code
 * TEAMS_WEBHOOK_URL} is set.
 */
@Component
public class SlackDigest implements SchedulingConfigurer {

  /** Days a digest covers, up to and including the day it is posted. */
  public static final int DAYS = 7;

  /** Most recurring incidents, and most files, listed in one digest. */
  static final int MAX_ITEMS = 5;

  private static final int MAX_TEXT = 140;
  static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH);
  private static final Logger log = LoggerFactory.getLogger(SlackDigest.class);

  private final RcaProperties properties;
  private final AnalysisHistoryService history;
  private final SlackNotifier slack;
  private TeamsNotifier teams;

  public SlackDigest(
      RcaProperties properties, AnalysisHistoryService history, SlackNotifier slack) {
    this.properties = properties;
    this.history = history;
    this.slack = slack;
  }

  /** Schedules the digest when {@code SLACK_DIGEST_CRON} is set. */
  @Override
  public void configureTasks(ScheduledTaskRegistrar registrar) {
    String cron = settings().getDigestCron();
    if (cron == null || cron.isBlank()) return;
    ZoneId zone = zone();
    CronTrigger trigger;
    try {
      trigger = new CronTrigger(cron.strip(), zone);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(
          "SLACK_DIGEST_CRON is not a valid cron expression: " + e.getMessage(), e);
    }
    registrar.addCronTask(new CronTask(this::postScheduled, trigger));
    log.info("Incident digest scheduled for '{}' in {}", cron.strip(), zone);
  }

  /**
   * Sets where the digest is also posted to Microsoft Teams; without it, it goes to Slack only.
   *
   * @param teams the Teams notifier, which posts nothing until {@code TEAMS_WEBHOOK_URL} is set
   */
  @Autowired(required = false)
  public void setTeams(TeamsNotifier teams) {
    this.teams = teams;
  }

  /** Posts the digest on schedule to Slack and Teams; a failure is logged, never thrown. */
  void postScheduled() {
    boolean toSlack = slack.isEnabled();
    boolean toTeams = teams != null && teams.isEnabled();
    if (!toSlack && !toTeams) {
      log.warn(
          "SLACK_DIGEST_CRON is set but neither SLACK_WEBHOOK_URL nor TEAMS_WEBHOOK_URL is;"
              + " no digest posted");
      return;
    }
    IncidentTrends trends;
    try {
      trends = history.trends(DAYS, zone());
    } catch (RuntimeException e) {
      log.warn("Could not post the incident digest: {}", e.getMessage());
      return;
    }
    String publicUrl = settings().getPublicUrl();
    if (toSlack) {
      try {
        if (!slack.notifyDigest(render(trends, publicUrl))) {
          log.warn("Slack did not accept the incident digest");
        }
      } catch (RuntimeException e) {
        log.warn("Could not post the incident digest to Slack: {}", e.getMessage());
      }
    }
    if (toTeams) {
      try {
        if (!teams.notifyDigest(trends, publicUrl)) {
          log.warn("Teams did not accept the incident digest");
        }
      } catch (RuntimeException e) {
        log.warn("Could not post the incident digest to Teams: {}", e.getMessage());
      }
    }
  }

  /**
   * Writes the digest for the given days as the Adaptive Card that Teams is sent.
   *
   * @param days days to cover, up to and including today (1 to 90)
   * @param zone time zone the days are counted in
   * @return the card as JSON
   * @throws IllegalStateException when Teams posts are not available in this service
   */
  public String renderTeams(int days, ZoneId zone) {
    if (teams == null) throw new IllegalStateException("Teams posts are not available");
    return teams.digestCard(history.trends(days, zone), settings().getPublicUrl()).toString();
  }

  /**
   * Writes the digest for the given days.
   *
   * @param days days to cover, up to and including today (1 to 90)
   * @param zone time zone the days are counted in
   * @return the digest in Slack's text format
   */
  public String render(int days, ZoneId zone) {
    return render(history.trends(days, zone), settings().getPublicUrl());
  }

  /**
   * Posts the digest for the given days to Slack.
   *
   * @param days days to cover, up to and including today (1 to 90)
   * @param zone time zone the days are counted in
   * @return whether Slack accepted the post
   */
  public boolean post(int days, ZoneId zone) {
    return slack.notifyDigest(render(days, zone));
  }

  /**
   * Returns the digest's time zone, {@code SLACK_DIGEST_ZONE}, or UTC when it is blank.
   *
   * @throws IllegalArgumentException when the zone is unknown
   */
  public ZoneId zone() {
    String id = settings().getDigestZone();
    if (id == null || id.isBlank()) return ZoneOffset.UTC;
    try {
      return ZoneId.of(id.strip());
    } catch (DateTimeException e) {
      throw new IllegalArgumentException("SLACK_DIGEST_ZONE is not a known time zone: " + id, e);
    }
  }

  private SlackProperties settings() {
    return properties.getAlerts().getSlack();
  }

  /**
   * Writes a digest of the given trends.
   *
   * @param trends the incidents to sum up
   * @param publicUrl where people reach this service (https), for links; may be blank
   * @return the digest in Slack's text format
   */
  static String render(IncidentTrends trends, String publicUrl) {
    String root = root(publicUrl);
    StringBuilder text = new StringBuilder("*Incident digest*").append(period(trends));
    if (trends.total() == 0) {
      text.append("\nNo incidents were analyzed.");
    } else {
      text.append("\n*")
          .append(trends.total())
          .append(trends.total() == 1 ? " incident*" : " incidents*");
      if (!trends.bySeverity().isEmpty()) text.append(": ").append(counts(trends.bySeverity()));
      if (!trends.bySource().isEmpty()) {
        text.append("\n*By source:* ").append(counts(trends.bySource()));
      }
      appendRecurring(text, trends.recurring(), root, zoneOf(trends));
      appendHotFiles(text, trends.hotFiles());
    }
    if (root != null) text.append("\n<").append(escape(root)).append("/|Open RCA Agent>");
    return text.toString();
  }

  private static void appendRecurring(
      StringBuilder text, List<RecurringIncident> recurring, String root, ZoneId zone) {
    if (recurring == null || recurring.isEmpty()) return;
    text.append("\n*Keeps coming back:*");
    for (RecurringIncident r : recurring.stream().limit(MAX_ITEMS).toList()) {
      text.append("\n• ")
          .append(escape(shorten(r.issueDescription())))
          .append(" — ")
          .append(r.count())
          .append(" times");
      if (r.lastSeen() != null) {
        text.append(", last ").append(DAY.format(r.lastSeen().atZone(zone)));
      }
      if (r.analysisIds() == null || r.analysisIds().isEmpty()) continue;
      String newest = r.analysisIds().getFirst();
      if (root == null) {
        text.append(" (`").append(escape(newest)).append("`)");
      } else {
        text.append(" (<")
            .append(escape(root))
            .append("/api/v1/rca/analyses/")
            .append(escape(URLEncoder.encode(newest, StandardCharsets.UTF_8)))
            .append("/postmortem|latest postmortem draft>)");
      }
    }
  }

  private static void appendHotFiles(StringBuilder text, List<HotFile> hotFiles) {
    if (hotFiles == null || hotFiles.isEmpty()) return;
    text.append("\n*Files that keep coming up:*");
    for (HotFile f : hotFiles.stream().limit(MAX_ITEMS).toList()) {
      text.append("\n• `")
          .append(escape(f.path()))
          .append("` — ")
          .append(f.incidents())
          .append(" incidents");
    }
  }

  /** Describes the window, such as {@code , Dec 11 to Dec 17 (UTC)}. */
  private static String period(IncidentTrends trends) {
    String window = window(trends);
    return window.isEmpty() ? "" : ", " + escape(window);
  }

  /**
   * Describes the window, such as {@code Dec 11 to Dec 17 (UTC)}, or returns an empty string when
   * it has no days.
   *
   * @param trends the incidents summed up
   * @return the window, as plain text
   */
  static String window(IncidentTrends trends) {
    List<DayCount> days = trends.perDay();
    if (days == null || days.isEmpty()) return "";
    LocalDate first = LocalDate.parse(days.getFirst().date());
    LocalDate last = LocalDate.parse(days.getLast().date());
    String range =
        first.equals(last) ? DAY.format(first) : DAY.format(first) + " to " + DAY.format(last);
    return range + " (" + trends.zone() + ")";
  }

  /** The zone the trends' days were counted in, so dates match the window; UTC if unknown. */
  static ZoneId zoneOf(IncidentTrends trends) {
    try {
      return trends.zone() == null ? ZoneOffset.UTC : ZoneId.of(trends.zone());
    } catch (DateTimeException e) {
      return ZoneOffset.UTC;
    }
  }

  private static String counts(Map<String, Integer> counts) {
    StringBuilder sb = new StringBuilder();
    for (Map.Entry<String, Integer> e : counts.entrySet()) {
      if (!sb.isEmpty()) sb.append(", ");
      sb.append(e.getValue()).append(' ').append(escape(e.getKey()));
    }
    return sb.toString();
  }

  static String root(String publicUrl) {
    if (publicUrl == null || !publicUrl.startsWith("https://")) return null;
    return publicUrl.endsWith("/") ? publicUrl.substring(0, publicUrl.length() - 1) : publicUrl;
  }

  private static String escape(String s) {
    return SlackNotifier.escape(s);
  }

  private static String shorten(String s) {
    if (s == null || s.length() <= MAX_TEXT) return s;
    return s.substring(0, MAX_TEXT - 1) + "…";
  }
}
