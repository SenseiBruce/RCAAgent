package com.rca.agent.alert;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Turns a PagerDuty v3 webhook into an {@link AlertEvent}.
 *
 * <p>Only {@code incident.triggered} and {@code incident.reopened} start an analysis. The incident
 * becomes one log line such as {@code 2026-12-13T10:00:00Z ERROR [PagerDuty #42 P1] service=Orders
 * API urgency=high: Checkout error rate above 5%}, which the log analyzers already understand.
 */
public final class PagerDutyParser {

  static final String SOURCE = "pagerduty";
  private static final int MAX_VALUE_CHARS = 300;
  private static final Duration LOOKBACK = Duration.ofHours(24);
  private static final Pattern LINE_BREAKS = Pattern.compile("[\\r\\n\\t]+");
  private static final List<String> STARTING_EVENTS =
      List.of("incident.triggered", "incident.reopened");

  private PagerDutyParser() {}

  /**
   * Whether a delivery is PagerDuty's test ping.
   *
   * @param payload the webhook JSON
   * @return true for a {@code pagey.ping} event
   */
  public static boolean isPing(JsonNode payload) {
    return "pagey.ping".equals(payload.path("event").path("event_type").asText());
  }

  /**
   * Parses a PagerDuty v3 webhook.
   *
   * @param payload the webhook JSON
   * @param repo repository to analyze, or {@code null}
   * @param branch branch to analyze, or {@code null}
   * @return the alert, or empty when the event doesn't start an analysis
   */
  public static Optional<AlertEvent> parse(JsonNode payload, String repo, String branch) {
    JsonNode event = payload.path("event");
    String type = event.path("event_type").asText("");
    if (!STARTING_EVENTS.contains(type)) return Optional.empty();
    JsonNode incident = event.path("data");
    if (!"incident".equals(incident.path("type").asText("incident"))) return Optional.empty();

    String id = clean(incident.path("id").asText(""));
    String title = clean(incident.path("title").asText(""));
    if (title.isBlank()) title = clean(incident.path("summary").asText(""));
    if (title.isBlank()) title = "incident";
    String service = clean(incident.path("service").path("summary").asText(""));
    String priority = clean(incident.path("priority").path("summary").asText(""));
    String urgency = clean(incident.path("urgency").asText(""));
    JsonNode numberNode = incident.path("number");
    String number = numberNode.isIntegralNumber() ? numberNode.asText() : "";

    Instant at = parseTime(incident.path("created_at").asText(null));
    if (type.equals("incident.reopened") || at == null) {
      Instant occurred = parseTime(event.path("occurred_at").asText(null));
      if (occurred != null) at = occurred;
    }

    return Optional.of(
        new AlertEvent(
            SOURCE,
            description(type, title, service, priority, urgency),
            logLine(at, number, priority, service, urgency, title),
            repo,
            branch,
            at == null ? null : at.minus(LOOKBACK) + " to " + at.plus(Duration.ofHours(1)),
            link(incident.path("html_url").asText("")),
            null,
            id.isBlank() ? null : SOURCE + "|" + id + "|" + type));
  }

  private static String description(
      String type, String title, String service, String priority, String urgency) {
    StringBuilder text = new StringBuilder("PagerDuty incident ");
    text.append(type.equals("incident.reopened") ? "reopened" : "triggered");
    if (!service.isBlank()) text.append(" on ").append(service);
    List<String> details = new ArrayList<>();
    if (!priority.isBlank()) details.add("priority " + priority);
    if (!urgency.isBlank()) details.add(urgency + " urgency");
    if (!details.isEmpty()) text.append(" (").append(String.join(", ", details)).append(")");
    return text.append(": ").append(title).toString();
  }

  private static String logLine(
      Instant at, String number, String priority, String service, String urgency, String title) {
    StringBuilder tag = new StringBuilder("PagerDuty");
    if (!number.isBlank()) tag.append(" #").append(number);
    if (!priority.isBlank()) tag.append(' ').append(priority);
    StringBuilder line =
        new StringBuilder()
            .append(at == null ? Instant.now() : at)
            .append(' ')
            .append(levelOf(urgency))
            .append(" [")
            .append(tag)
            .append(']');
    if (!service.isBlank()) line.append(" service=").append(service);
    if (!urgency.isBlank()) line.append(" urgency=").append(urgency);
    return line.append(": ").append(title).toString();
  }

  private static String levelOf(String urgency) {
    return "low".equals(urgency.toLowerCase(Locale.ROOT)) ? "WARN" : "ERROR";
  }

  private static String link(String candidate) {
    return candidate.toLowerCase(Locale.ROOT).startsWith("https://") ? candidate : null;
  }

  /** Keeps a value on one line and short, so it can't add log lines of its own. */
  private static String clean(String value) {
    String oneLine = LINE_BREAKS.matcher(value).replaceAll(" ").trim();
    return oneLine.length() > MAX_VALUE_CHARS
        ? oneLine.substring(0, MAX_VALUE_CHARS) + "…"
        : oneLine;
  }

  private static Instant parseTime(String value) {
    if (value == null || value.isBlank()) return null;
    try {
      return OffsetDateTime.parse(value).toInstant();
    } catch (DateTimeParseException e) {
      return null;
    }
  }
}
