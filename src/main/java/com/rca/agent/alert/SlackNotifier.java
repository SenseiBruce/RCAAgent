package com.rca.agent.alert;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rca.agent.config.RcaProperties;
import com.rca.agent.model.RcaResponse;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Posts analysis results to a Slack incoming webhook, when one is configured. */
@Component
public class SlackNotifier {

  private static final Logger log = LoggerFactory.getLogger(SlackNotifier.class);
  private static final Duration TIMEOUT = Duration.ofSeconds(10);
  private static final int MAX_FIELD = 600;

  private final RcaProperties properties;
  private final HttpClient http;
  private final ObjectMapper mapper = new ObjectMapper();

  @Autowired
  public SlackNotifier(RcaProperties properties) {
    this(properties, HttpClient.newBuilder().connectTimeout(TIMEOUT).build());
  }

  SlackNotifier(RcaProperties properties, HttpClient http) {
    this.properties = properties;
    this.http = http;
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
    appendLink(text, event.link());
    if (result.analysisId() != null) {
      text.append("\nAnalysis id: `").append(escape(result.analysisId())).append('`');
    }
    return post(text.toString());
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
    if (s == null || s.length() <= MAX_FIELD) return s;
    return s.substring(0, MAX_FIELD - 1) + "…";
  }
}
