package com.rca.agent.alert;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Posts analysis results to a Microsoft Teams channel, when a Teams webhook is configured.
 *
 * <p>Each post is an Adaptive Card, the format that both a Teams Workflows webhook ("Post to a
 * channel when a webhook request is received") and an older incoming webhook accept. Like the Slack
 * post, a result names up to {@value #MAX_SEEN_BEFORE} past incidents that read like it and links
 * to the alert and, when {@code RCA_PUBLIC_URL} is set, the postmortem draft.
 */
@Component
public class TeamsNotifier {

  private static final Logger log = LoggerFactory.getLogger(TeamsNotifier.class);
  private static final Duration TIMEOUT = Duration.ofSeconds(10);
  private static final int MAX_FIELD = 600;
  private static final int MAX_PAST_FIELD = 140;
  private static final String CARD_TYPE = "application/vnd.microsoft.card.adaptive";
  private static final int MAX_SEEN_BEFORE = SlackNotifier.MAX_SEEN_BEFORE;
  private static final double SEEN_BEFORE_SIMILARITY = SlackNotifier.SEEN_BEFORE_SIMILARITY;

  private final RcaProperties properties;
  private final HttpClient http;
  private final AnalysisHistoryService history;
  private final ObjectMapper mapper = new ObjectMapper();

  @Autowired
  public TeamsNotifier(RcaProperties properties, AnalysisHistoryService history) {
    this(properties, HttpClient.newBuilder().connectTimeout(TIMEOUT).build(), history);
  }

  TeamsNotifier(RcaProperties properties, HttpClient http, AnalysisHistoryService history) {
    this.properties = properties;
    this.http = http;
    this.history = history;
  }

  /** Returns whether a Teams webhook is configured (https only). */
  public boolean isEnabled() {
    String url = properties.getAlerts().getTeams().getWebhookUrl();
    return url != null && url.startsWith("https://");
  }

  /**
   * Posts a finished analysis.
   *
   * @param event the alert that started it
   * @param result the analysis result
   * @return whether Teams accepted the post
   */
  public boolean notifyResult(AlertEvent event, RcaResponse result) {
    if (!isEnabled()) return false;
    ObjectNode card = card();
    ArrayNode body = (ArrayNode) card.get("body");
    heading(body, "Root cause analysis for " + event.source());
    text(body, shorten(event.issueDescription(), MAX_FIELD));
    ArrayNode facts = body.addObject().put("type", "FactSet").putArray("facts");
    fact(facts, "Severity", result.severity());
    fact(facts, "Analysis id", result.analysisId());
    heading(body, "Root cause");
    text(body, shorten(result.rootCause(), MAX_FIELD));
    if (result.recommendations() != null && !result.recommendations().isEmpty()) {
      heading(body, "First step");
      text(body, shorten(result.recommendations().getFirst(), MAX_FIELD));
    }
    addSeenBefore(body, result.analysisId());
    ArrayNode actions = card.putArray("actions");
    addLink(actions, "Open the alert", event.link());
    addLink(actions, "Postmortem draft", postmortemUrl(result.analysisId()));
    if (actions.isEmpty()) card.remove("actions");
    return post(card);
  }

  /**
   * Posts that an analysis could not be completed.
   *
   * @param event the alert that started it
   * @param reason a short reason
   * @return whether Teams accepted the post
   */
  public boolean notifyFailure(AlertEvent event, String reason) {
    if (!isEnabled()) return false;
    ObjectNode card = card();
    ArrayNode body = (ArrayNode) card.get("body");
    heading(body, "Root cause analysis failed for " + event.source());
    text(body, shorten(event.issueDescription(), MAX_FIELD));
    heading(body, "Reason");
    text(body, shorten(reason, MAX_FIELD));
    ArrayNode actions = card.putArray("actions");
    addLink(actions, "Open the alert", event.link());
    if (actions.isEmpty()) card.remove("actions");
    return post(card);
  }

  /** Names past incidents that read like this one, so the team can see a problem coming back. */
  private void addSeenBefore(ArrayNode body, String analysisId) {
    if (history == null || analysisId == null) return;
    List<SimilarAnalysis> past;
    try {
      past =
          history.similarTo(analysisId, MAX_SEEN_BEFORE + 3).orElse(List.of()).stream()
              .filter(s -> s.score() >= SEEN_BEFORE_SIMILARITY)
              .limit(MAX_SEEN_BEFORE)
              .toList();
    } catch (RuntimeException e) {
      log.warn("Could not look up similar incidents for Teams: {}", e.getMessage());
      return;
    }
    if (past.isEmpty()) return;
    heading(body, "Seen before");
    for (SimilarAnalysis s : past) {
      StringBuilder line = new StringBuilder("- ");
      line.append(shorten(s.issueDescription(), MAX_PAST_FIELD));
      if (s.rootCause() != null && !s.rootCause().isBlank()) {
        line.append(" — root cause: ").append(shorten(s.rootCause(), MAX_PAST_FIELD));
      }
      line.append(" (");
      if (s.createdAt() != null) {
        line.append(s.createdAt().atZone(ZoneOffset.UTC).toLocalDate()).append(", ");
      }
      line.append(reviewLabel(s.feedback())).append(", ").append(s.id()).append(')');
      text(body, line.toString());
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

  private String postmortemUrl(String analysisId) {
    String base = properties.getAlerts().getSlack().getPublicUrl();
    if (analysisId == null || base == null || !base.startsWith("https://")) return null;
    String root = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    String id = URLEncoder.encode(analysisId, StandardCharsets.UTF_8);
    return root + "/api/v1/rca/analyses/" + id + "/postmortem";
  }

  /** An empty Adaptive Card; its body is filled in by the caller. */
  private ObjectNode card() {
    ObjectNode card = mapper.createObjectNode();
    card.put("$schema", "http://adaptivecards.io/schemas/adaptive-card.json");
    card.put("type", "AdaptiveCard");
    card.put("version", "1.4");
    card.putArray("body");
    return card;
  }

  private static void heading(ArrayNode body, String text) {
    body.addObject()
        .put("type", "TextBlock")
        .put("text", plain(text))
        .put("weight", "Bolder")
        .put("wrap", true);
  }

  private static void text(ArrayNode body, String text) {
    body.addObject().put("type", "TextBlock").put("text", plain(text)).put("wrap", true);
  }

  private static void fact(ArrayNode facts, String title, String value) {
    if (value == null || value.isBlank()) return;
    facts.addObject().put("title", title).put("value", plain(value));
  }

  private static void addLink(ArrayNode actions, String title, String url) {
    if (url == null || !url.startsWith("https://")) return;
    actions.addObject().put("type", "Action.OpenUrl").put("title", title).put("url", url);
  }

  private boolean post(ObjectNode card) {
    ObjectNode message = mapper.createObjectNode().put("type", "message");
    message.putArray("attachments").addObject().put("contentType", CARD_TYPE).set("content", card);
    try {
      HttpRequest request =
          HttpRequest.newBuilder(URI.create(properties.getAlerts().getTeams().getWebhookUrl()))
              .timeout(TIMEOUT)
              .header("Content-Type", "application/json")
              .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(message)))
              .build();
      HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() / 100 != 2) {
        log.warn("Teams webhook returned {}", response.statusCode());
        return false;
      }
      return true;
    } catch (IOException | IllegalArgumentException e) {
      log.warn("Teams post failed: {}", e.getMessage());
      return false;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  /**
   * Keeps alert text from turning into a Markdown link in the card, so a crafted alert title can't
   * show a link of its own; everything else reads as written.
   */
  static String plain(String s) {
    if (s == null) return "";
    return s.replace("](", "] (");
  }

  private static String shorten(String s, int max) {
    if (s == null || s.length() <= max) return s;
    return s.substring(0, max - 1) + "…";
  }
}
