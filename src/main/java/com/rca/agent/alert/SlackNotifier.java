package com.rca.agent.alert;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rca.agent.config.RcaProperties;
import com.rca.agent.history.AnalysisHistoryService;
import com.rca.agent.history.FeedbackVerdict;
import com.rca.agent.history.SimilarAnalysis;
import com.rca.agent.model.RcaResponse;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Posts analysis results to a Slack incoming webhook, when one is configured.
 *
 * <p>A result also names up to {@value #MAX_SEEN_BEFORE} past incidents that read like it, with how
 * they were reviewed, and links to the postmortem draft when {@code RCA_PUBLIC_URL} is set.
 */
@Component
public class SlackNotifier {

  private static final Logger log = LoggerFactory.getLogger(SlackNotifier.class);
  private static final Duration TIMEOUT = Duration.ofSeconds(10);
  private static final int MAX_FIELD = 600;
  private static final int MAX_PAST_FIELD = 140;

  /** Most past incidents named in one post. */
  static final int MAX_SEEN_BEFORE = 2;

  /** How alike a past incident must read to be named in a post. */
  static final double SEEN_BEFORE_SIMILARITY = 0.3;

  private final RcaProperties properties;
  private final HttpClient http;
  private final AnalysisHistoryService history;
  private final ObjectMapper mapper = new ObjectMapper();

  @Autowired
  public SlackNotifier(RcaProperties properties, AnalysisHistoryService history) {
    this(properties, HttpClient.newBuilder().connectTimeout(TIMEOUT).build(), history);
  }

  /** Creates a notifier that names no past incidents. */
  public SlackNotifier(RcaProperties properties) {
    this(properties, null);
  }

  SlackNotifier(RcaProperties properties, HttpClient http, AnalysisHistoryService history) {
    this.properties = properties;
    this.http = http;
    this.history = history;
  }

  /** Returns whether a Slack webhook is configured. */
  public boolean isEnabled() {
    String url = properties.getAlerts().getSlack().getWebhookUrl();
    return url != null && url.startsWith("https://");
  }

  /**
   * Posts a finished analysis.
   *
   * @param event the alert that started it
   * @param result the analysis result
   * @return whether Slack accepted the post
   */
  public boolean notifyResult(AlertEvent event, RcaResponse result) {
    StringBuilder text =
        new StringBuilder("*Root cause analysis* for ")
            .append(escape(event.source()))
            .append(": ")
            .append(escape(shorten(event.issueDescription())))
            .append("\n*Severity:* ")
            .append(escape(result.severity()))
            .append("\n*Root cause:* ")
            .append(escape(shorten(result.rootCause())));
    if (result.recommendations() != null && !result.recommendations().isEmpty()) {
      text.append("\n*First step:* ").append(escape(shorten(result.recommendations().getFirst())));
    }
    appendSeenBefore(text, result.analysisId());
    appendLink(text, event.link());
    appendPostmortemLink(text, result.analysisId());
    if (result.analysisId() != null) {
      text.append("\nAnalysis id: `").append(escape(result.analysisId())).append('`');
    }
    return post(text.toString());
  }

  /** Names past incidents that read like this one, so the team can see a problem coming back. */
  private void appendSeenBefore(StringBuilder text, String analysisId) {
    if (history == null || analysisId == null) return;
    List<SimilarAnalysis> past;
    try {
      past =
          history.similarTo(analysisId, MAX_SEEN_BEFORE + 3).orElse(List.of()).stream()
              .filter(s -> s.score() >= SEEN_BEFORE_SIMILARITY)
              .limit(MAX_SEEN_BEFORE)
              .toList();
    } catch (RuntimeException e) {
      log.warn("Could not look up similar incidents for Slack: {}", e.getMessage());
      return;
    }
    if (past.isEmpty()) return;
    text.append("\n*Seen before:*");
    for (SimilarAnalysis s : past) {
      text.append("\n• ").append(escape(shorten(s.issueDescription(), MAX_PAST_FIELD)));
      if (s.rootCause() != null && !s.rootCause().isBlank()) {
        text.append(" — root cause: ").append(escape(shorten(s.rootCause(), MAX_PAST_FIELD)));
      }
      text.append(" (");
      if (s.createdAt() != null) {
        text.append(s.createdAt().atZone(ZoneOffset.UTC).toLocalDate()).append(", ");
      }
      text.append(reviewLabel(s.feedback())).append(", `").append(escape(s.id())).append("`)");
    }
  }

  private static String reviewLabel(FeedbackVerdict verdict) {
    if (verdict == null) return "not reviewed";
    return switch (verdict) {
      case CORRECT -> "reviewed: correct";
      case PARTIAL -> "reviewed: partly correct";
      case WRONG -> "reviewed: wrong";
    };
  }

  private void appendPostmortemLink(StringBuilder text, String analysisId) {
    String base = properties.getAlerts().getSlack().getPublicUrl();
    if (analysisId == null || base == null || !base.startsWith("https://")) return;
    String root = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    text.append("\n<")
        .append(escape(root))
        .append("/api/v1/rca/analyses/")
        .append(escape(URLEncoder.encode(analysisId, StandardCharsets.UTF_8)))
        .append("/postmortem|Postmortem draft>");
  }

  /**
   * Posts that an analysis could not be completed.
   *
   * @param event the alert that started it
   * @param reason a short reason
   * @return whether Slack accepted the post
   */
  public boolean notifyFailure(AlertEvent event, String reason) {
    StringBuilder text =
        new StringBuilder("*Root cause analysis failed* for ")
            .append(escape(event.source()))
            .append(": ")
            .append(escape(shorten(event.issueDescription())))
            .append("\n*Reason:* ")
            .append(escape(shorten(reason)));
    appendLink(text, event.link());
    return post(text.toString());
  }

  /**
   * Posts a digest of recent incidents, already in Slack's text format.
   *
   * @param text the digest
   * @return whether Slack accepted the post
   */
  public boolean notifyDigest(String text) {
    return post(text);
  }

  private boolean post(String text) {
    if (!isEnabled()) return false;
    try {
      HttpRequest request =
          HttpRequest.newBuilder(URI.create(properties.getAlerts().getSlack().getWebhookUrl()))
              .timeout(TIMEOUT)
              .header("Content-Type", "application/json")
              .POST(
                  HttpRequest.BodyPublishers.ofString(
                      mapper.writeValueAsString(Map.of("text", text))))
              .build();
      HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() / 100 != 2) {
        log.warn("Slack webhook returned {}", response.statusCode());
        return false;
      }
      return true;
    } catch (IOException e) {
      log.warn("Slack post failed: {}", e.getMessage());
      return false;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  private static void appendLink(StringBuilder text, String link) {
    if (link != null && link.startsWith("https://")) {
      text.append("\n<").append(escape(link)).append("|Open the alert>");
    }
  }

  static String escape(String s) {
    if (s == null) return "";
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
  }

  private static String shorten(String s) {
    return shorten(s, MAX_FIELD);
  }

  private static String shorten(String s, int max) {
    if (s == null || s.length() <= max) return s;
    return s.substring(0, max - 1) + "…";
  }
}
