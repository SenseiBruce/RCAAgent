package com.rca.agent.alert;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.rca.agent.config.RcaProperties;
import com.rca.agent.history.AnalysisHistoryService;
import com.rca.agent.history.IncidentTrends;
import com.rca.agent.history.IncidentTrends.DayCount;
import com.rca.agent.history.IncidentTrends.HotFile;
import com.rca.agent.history.IncidentTrends.RecurringIncident;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

class SlackDigestTest {

  private static final Instant LAST = Instant.parse("2026-12-16T09:00:00Z");

  private RcaProperties properties;
  private AnalysisHistoryService history;
  private SlackNotifier slack;
  private SlackDigest digest;

  @BeforeEach
  void setUp() {
    properties = new RcaProperties();
    history = mock(AnalysisHistoryService.class);
    slack = mock(SlackNotifier.class);
    digest = new SlackDigest(properties, history, slack);
  }

  private static List<DayCount> week() {
    List<DayCount> days = new ArrayList<>();
    for (int d = 11; d <= 17; d++) days.add(new DayCount("2026-12-" + d, 0, Map.of()));
    return days;
  }

  private static IncidentTrends trends(
      int total,
      Map<String, Integer> bySeverity,
      List<HotFile> hotFiles,
      List<RecurringIncident> recurring) {
    return new IncidentTrends(
        Instant.parse("2026-12-11T00:00:00Z"),
        Instant.parse("2026-12-18T00:00:00Z"),
        "UTC",
        7,
        total,
        bySeverity,
        total == 0 ? Map.of() : Map.of("sentry", total),
        week(),
        hotFiles,
        recurring);
  }

  private static RecurringIncident recurring(String description, int count, String id) {
    return new RecurringIncident(description, "HIGH", count, LAST, LAST, List.of(id, "older"));
  }

  private static IncidentTrends busyWeek() {
    Map<String, Integer> bySeverity = new LinkedHashMap<>();
    bySeverity.put("CRITICAL", 1);
    bySeverity.put("HIGH", 3);
    return trends(
        4,
        bySeverity,
        List.of(new HotFile("src/Pool<T>.java", 3, LAST, List.of("a", "b", "c"))),
        List.of(recurring("Hikari pool timeout & retries", 3, "id-1")));
  }

  @Test
  void render_quietWeek_saysSo() {
    String text = SlackDigest.render(trends(0, Map.of(), List.of(), List.of()), null);

    assertThat(text)
        .isEqualTo("*Incident digest*, Dec 11 to Dec 17 (UTC)\nNo incidents were analyzed.");
  }

  @Test
  void render_listsCountsRecurringIncidentsAndFiles() {
    String text = SlackDigest.render(busyWeek(), "");

    assertThat(text)
        .startsWith("*Incident digest*, Dec 11 to Dec 17 (UTC)\n*4 incidents*: 1 CRITICAL, 3 HIGH")
        .contains("\n*By source:* 4 sentry")
        .contains("\n*Keeps coming back:*\n• Hikari pool timeout &amp; retries — 3 times")
        .contains(", last Dec 16 (`id-1`)")
        .contains("\n*Files that keep coming up:*\n• `src/Pool&lt;T&gt;.java` — 3 incidents")
        .doesNotContain("<http");
  }

  @Test
  void render_withPublicUrl_linksPostmortemAndWebApp() {
    String text = SlackDigest.render(busyWeek(), "https://rca.example.com/");

    assertThat(text)
        .contains("(<https://rca.example.com/api/v1/rca/analyses/id-1/postmortem|latest postmortem")
        .endsWith("\n<https://rca.example.com/|Open RCA Agent>")
        .doesNotContain("`id-1`");
  }

  @Test
  void render_ignoresNonHttpsPublicUrl() {
    assertThat(SlackDigest.render(busyWeek(), "http://rca.example.com")).doesNotContain("<http");
  }

  @Test
  void render_singleIncidentAndSingleDay() {
    IncidentTrends one =
        new IncidentTrends(
            LAST,
            LAST,
            "Asia/Kolkata",
            1,
            1,
            Map.of("LOW", 1),
            Map.of("api", 1),
            List.of(new DayCount("2026-12-16", 1, Map.of("LOW", 1))),
            List.of(),
            List.of());

    String expected =
        "*Incident digest*, Dec 16 (Asia/Kolkata)\n*1 incident*: 1 LOW\n*By source:* 1 api";
    assertThat(SlackDigest.render(one, null)).isEqualTo(expected);
  }

  @Test
  void render_givesLastSeenDatesInTheDigestZone() {
    Instant lateEvening = Instant.parse("2026-12-16T20:00:00Z");
    RecurringIncident late =
        new RecurringIncident("Disk full", "HIGH", 2, LAST, lateEvening, List.of("id-9"));
    IncidentTrends kolkata =
        new IncidentTrends(
            LAST,
            lateEvening,
            "Asia/Kolkata",
            7,
            2,
            Map.of("HIGH", 2),
            Map.of("api", 2),
            week(),
            List.of(),
            List.of(late));

    assertThat(SlackDigest.render(kolkata, null)).contains("Disk full — 2 times, last Dec 17");
  }

  @Test
  void render_listsAtMostFiveOfEach() {
    List<RecurringIncident> many = new ArrayList<>();
    List<HotFile> files = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      many.add(recurring("issue " + i, 2, "id-" + i));
      files.add(new HotFile("File" + i + ".java", 2, LAST, List.of("x")));
    }

    String text = SlackDigest.render(trends(16, Map.of("HIGH", 16), files, many), null);

    assertThat(text).contains("issue 4").doesNotContain("issue 5");
    assertThat(text).contains("File4.java").doesNotContain("File5.java");
  }

  @Test
  void render_usesHistoryTrends() {
    when(history.trends(7, ZoneOffset.UTC)).thenReturn(busyWeek());

    assertThat(digest.render(7, ZoneOffset.UTC)).contains("*4 incidents*");
  }

  @Test
  void zone_defaultsToUtcAndRejectsUnknownZones() {
    assertThat(digest.zone()).isEqualTo(ZoneId.of("UTC"));
    properties.getAlerts().getSlack().setDigestZone(" ");
    assertThat(digest.zone()).isEqualTo(ZoneOffset.UTC);
    properties.getAlerts().getSlack().setDigestZone("Asia/Kolkata");
    assertThat(digest.zone()).isEqualTo(ZoneId.of("Asia/Kolkata"));
    properties.getAlerts().getSlack().setDigestZone("Mars/Olympus");
    assertThatThrownBy(digest::zone).hasMessageContaining("SLACK_DIGEST_ZONE");
  }

  @Test
  void configureTasks_withoutCron_schedulesNothing() {
    ScheduledTaskRegistrar registrar = new ScheduledTaskRegistrar();

    digest.configureTasks(registrar);

    assertThat(registrar.getCronTaskList()).isEmpty();
  }

  @Test
  void configureTasks_withCron_schedulesTheDigest() {
    properties.getAlerts().getSlack().setDigestCron(" 0 0 9 * * MON ");
    ScheduledTaskRegistrar registrar = new ScheduledTaskRegistrar();

    digest.configureTasks(registrar);

    assertThat(registrar.getCronTaskList()).hasSize(1);
    assertThat(registrar.getCronTaskList().getFirst().getExpression()).isEqualTo("0 0 9 * * MON");
  }

  @Test
  void configureTasks_invalidCron_failsWithTheSetting() {
    properties.getAlerts().getSlack().setDigestCron("every monday");

    assertThatThrownBy(() -> digest.configureTasks(new ScheduledTaskRegistrar()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("SLACK_DIGEST_CRON");
  }

  @Test
  void postScheduled_postsTheWeekToSlack() {
    when(slack.isEnabled()).thenReturn(true);
    when(history.trends(SlackDigest.DAYS, ZoneId.of("UTC"))).thenReturn(busyWeek());
    when(slack.notifyDigest(any())).thenReturn(false);

    digest.postScheduled();

    verify(slack).notifyDigest(contains("*4 incidents*"));
  }

  @Test
  void postScheduled_withoutSlack_postsNothing() {
    when(slack.isEnabled()).thenReturn(false);

    digest.postScheduled();

    verify(slack, never()).notifyDigest(any());
  }

  @Test
  void postScheduled_whenHistoryFails_doesNotThrow() {
    when(slack.isEnabled()).thenReturn(true);
    when(history.trends(anyInt(), any())).thenThrow(new IllegalStateException("disk"));

    digest.postScheduled();

    verify(slack, never()).notifyDigest(any());
  }

  @Test
  void postScheduled_postsToTeamsToo() {
    TeamsNotifier teams = mock(TeamsNotifier.class);
    digest.setTeams(teams);
    properties.getAlerts().getSlack().setPublicUrl("https://rca.example.com");
    IncidentTrends week = busyWeek();
    when(slack.isEnabled()).thenReturn(true);
    when(teams.isEnabled()).thenReturn(true);
    when(history.trends(SlackDigest.DAYS, ZoneId.of("UTC"))).thenReturn(week);
    when(slack.notifyDigest(any())).thenThrow(new IllegalStateException("slack down"));

    digest.postScheduled();

    verify(history).trends(anyInt(), any());
    verify(teams).notifyDigest(week, "https://rca.example.com");
  }

  @Test
  void postScheduled_withOnlyTeams_postsToTeams() {
    TeamsNotifier teams = mock(TeamsNotifier.class);
    digest.setTeams(teams);
    IncidentTrends week = busyWeek();
    when(slack.isEnabled()).thenReturn(false);
    when(teams.isEnabled()).thenReturn(true);
    when(history.trends(SlackDigest.DAYS, ZoneId.of("UTC"))).thenReturn(week);

    digest.postScheduled();

    verify(slack, never()).notifyDigest(any());
    verify(teams).notifyDigest(week, null);
  }

  @Test
  void postScheduled_withTeamsOff_postsNothingThere() {
    TeamsNotifier teams = mock(TeamsNotifier.class);
    digest.setTeams(teams);
    when(slack.isEnabled()).thenReturn(false);
    when(teams.isEnabled()).thenReturn(false);

    digest.postScheduled();

    verify(teams, never()).notifyDigest(any(), any());
    verify(history, never()).trends(anyInt(), any());
  }

  @Test
  void renderTeams_writesTheCardAsJson() {
    TeamsNotifier teams = new TeamsNotifier(properties, history);
    digest.setTeams(teams);
    when(history.trends(7, ZoneOffset.UTC)).thenReturn(busyWeek());

    String json = digest.renderTeams(7, ZoneOffset.UTC);

    assertThat(json)
        .contains("\"type\":\"AdaptiveCard\"")
        .contains("Incident digest, Dec 11 to Dec 17 (UTC)")
        .contains("Hikari pool timeout & retries");
  }

  @Test
  void renderTeams_withoutTeams_fails() {
    assertThatThrownBy(() -> digest.renderTeams(7, ZoneOffset.UTC))
        .isInstanceOf(IllegalStateException.class);
  }
}
