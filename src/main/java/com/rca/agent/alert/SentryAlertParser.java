package com.rca.agent.alert;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Turns a Sentry integration webhook into an {@link AlertEvent}.
 *
 * <p>Handles {@code event_alert} (an alert rule fired, with the full event and stack trace) and
 * {@code issue} with action {@code created} (a new issue, title only). Stack frames become log
 * lines such as {@code at com.app.UserService.login(UserService.java:42)}, which the code and git
 * analyzers already understand.
 */
public final class SentryAlertParser {

  static final String SOURCE = "sentry";
  private static final int MAX_FRAMES = 30;
  private static final Duration LOOKBACK = Duration.ofHours(24);

  private SentryAlertParser() {}

  /**
   * Parses a Sentry webhook.
   *
   * @param resource the {@code Sentry-Hook-Resource} header
   * @param payload the webhook JSON
   * @param repo repository to analyze, or {@code null}
   * @param branch branch to analyze, or {@code null}
   * @return the alert, or empty for resources and actions that are not alerts
   */
  public static Optional<AlertEvent> parse(
      String resource, JsonNode payload, String repo, String branch) {
    JsonNode data = payload.path("data");
    if ("event_alert".equals(resource) && data.has("event")) {
      return Optional.of(fromEvent(data.path("event"), data.path("triggered_rule"), repo, branch));
    }
    if ("issue".equals(resource)
        && "created".equals(payload.path("action").asText())
        && data.has("issue")) {
      return Optional.of(fromIssue(data.path("issue"), repo, branch));
    }
    return Optional.empty();
  }

  private static AlertEvent fromEvent(JsonNode event, JsonNode rule, String repo, String branch) {
    String title = event.path("title").asText("Sentry alert");
    String culprit = event.path("culprit").asText("");
    Instant when = parseTime(event.path("datetime").asText(null));
    String stamp = when.toString();
    String level = levelOf(event.path("level").asText("error"));

    List<String> lines = new ArrayList<>();
    for (JsonNode exception : event.path("exception").path("values")) {
      String type = exception.path("type").asText("Exception");
      String value = exception.path("value").asText("");
      lines.add(stamp + " " + level + " " + type + (value.isEmpty() ? "" : ": " + value));
      JsonNode frames = exception.path("stacktrace").path("frames");
      // Sentry lists frames oldest first; a stack trace reads newest first.
      int added = 0;
      for (int i = frames.size() - 1; i >= 0 && added < MAX_FRAMES; i--, added++) {
        lines.add(stamp + " " + level + " " + frameLine(frames.get(i)));
      }
    }
    if (lines.isEmpty()) {
      lines.add(stamp + " " + level + " " + title);
    }

    StringBuilder description = new StringBuilder("Sentry alert: ").append(title);
    if (!culprit.isBlank()) description.append(" (in ").append(culprit).append(")");
    String ruleLabel = rule.path("label").asText("");
    if (!ruleLabel.isBlank()) description.append(". Rule: ").append(ruleLabel);

    return new AlertEvent(
        SOURCE,
        description.toString(),
        String.join("\n", lines),
        repo,
        branch,
        when.minus(LOOKBACK) + " to " + when.plus(Duration.ofHours(1)),
        blankToNull(event.path("web_url").asText(null)),
        null,
        fingerprint(event.path("issue_id"), title, culprit));
  }

  private static AlertEvent fromIssue(JsonNode issue, String repo, String branch) {
    String title = issue.path("title").asText("Sentry issue");
    String culprit = issue.path("culprit").asText("");
    Instant firstSeen = parseTime(issue.path("firstSeen").asText(null));
    StringBuilder description = new StringBuilder("New Sentry issue: ").append(title);
    if (!culprit.isBlank()) description.append(" (in ").append(culprit).append(")");
    return new AlertEvent(
        SOURCE,
        description.toString(),
        firstSeen + " " + levelOf(issue.path("level").asText("error")) + " " + title,
        repo,
        branch,
        firstSeen.minus(LOOKBACK) + " to " + firstSeen.plus(Duration.ofHours(1)),
        blankToNull(issue.path("web_url").asText(issue.path("permalink").asText(null))),
        null,
        fingerprint(issue.path("id"), title, culprit));
  }

  /**
   * Alerts for the same Sentry issue are repeats, whether they come from an alert rule or the new
   * issue webhook. Without an issue id, the title and culprit stand in for it.
   */
  private static String fingerprint(JsonNode issueId, String title, String culprit) {
    String id = issueId.asText("");
    if (!id.isBlank()) return SOURCE + "|issue|" + id;
    return SOURCE + "|" + title + "|" + culprit;
  }

  private static String frameLine(JsonNode frame) {
    String file = frame.path("filename").asText(frame.path("abs_path").asText("unknown"));
    String function = frame.path("function").asText("?");
    String module = frame.path("module").asText("");
    int line = frame.path("lineno").asInt(0);
    String owner = module.isBlank() ? "" : module + ".";
    return "at " + owner + function + "(" + file + (line > 0 ? ":" + line : "") + ")";
  }

  private static String levelOf(String sentryLevel) {
    return switch (sentryLevel) {
      case "fatal" -> "FATAL";
      case "warning" -> "WARN";
      case "info" -> "INFO";
      case "debug" -> "DEBUG";
      default -> "ERROR";
    };
  }

  private static Instant parseTime(String value) {
    if (value == null) return Instant.now();
    try {
      return Instant.parse(value);
    } catch (DateTimeParseException e) {
      return Instant.now();
    }
  }

  private static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s;
  }
}
