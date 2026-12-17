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
 * Turns an Opsgenie webhook integration delivery into an {@link AlertEvent}.
 *
 * <p>Only the {@code Create} action starts an analysis. The alert becomes one log line such as
 * {@code 2026-12-13T10:00:00Z ERROR [Opsgenie #1791 P1] entity=checkout-api source=Datadog
 * tags=prod,db: Checkout error rate above 5%}, followed by the lines of its description, which
 * often hold the error itself.
 */
public final class OpsgenieParser {

  static final String SOURCE = "opsgenie";

  /** Most description lines kept as log lines. */
  static final int MAX_DESCRIPTION_LINES = 200;

  private static final int MAX_VALUE_CHARS = 300;
  private static final int MAX_LINE_CHARS = 2000;
  private static final Duration LOOKBACK = Duration.ofHours(24);
  private static final Pattern LINE_BREAKS = Pattern.compile("[\\r\\n\\t]+");
  private static final Pattern LOW_PRIORITY = Pattern.compile("(?i)P[45]");

  private OpsgenieParser() {}

  /**
   * Parses an Opsgenie webhook integration delivery.
   *
   * @param payload the webhook JSON
   * @param repo repository to analyze, or {@code null}
   * @param branch branch to analyze, or {@code null}
   * @return the alert, or empty when the action doesn't start an analysis
   */
  public static Optional<AlertEvent> parse(JsonNode payload, String repo, String branch) {
    if (!"create".equalsIgnoreCase(payload.path("action").asText(""))) return Optional.empty();
    JsonNode alert = payload.path("alert");
    String id = clean(alert.path("alertId").asText(""));
    String tinyId = clean(alert.path("tinyId").asText(""));
    String message = clean(alert.path("message").asText(""));
    if (message.isBlank()) message = "alert";
    String priority = clean(alert.path("priority").asText(""));
    String entity = clean(alert.path("entity").asText(""));
    String origin = clean(alert.path("source").asText(""));
    String tags = clean(tags(alert.path("tags")));
    Instant at = parseTime(alert.path("createdAt"));

    StringBuilder tag = new StringBuilder("Opsgenie");
    if (!tinyId.isBlank()) tag.append(" #").append(tinyId);
    if (!priority.isBlank()) tag.append(' ').append(priority);
    StringBuilder line =
        new StringBuilder()
            .append(at == null ? Instant.now() : at)
            .append(' ')
            .append(LOW_PRIORITY.matcher(priority).matches() ? "WARN" : "ERROR")
            .append(" [")
            .append(tag)
            .append(']');
    if (!entity.isBlank()) line.append(" entity=").append(entity);
    if (!origin.isBlank()) line.append(" source=").append(origin);
    if (!tags.isBlank()) line.append(" tags=").append(tags);
    line.append(": ").append(message);
    appendDescription(line, alert.path("description").asText(""));

    return Optional.of(
        new AlertEvent(
            SOURCE,
            description(message, priority, entity),
            line.toString(),
            repo,
            branch,
            at == null ? null : at.minus(LOOKBACK) + " to " + at.plus(Duration.ofHours(1)),
            null,
            null,
            id.isBlank() ? null : SOURCE + "|" + id));
  }

  private static String description(String message, String priority, String entity) {
    StringBuilder text = new StringBuilder("Opsgenie alert");
    if (!entity.isBlank()) text.append(" on ").append(entity);
    if (!priority.isBlank()) text.append(" (priority ").append(priority).append(')');
    return text.append(": ").append(message).toString();
  }

  /** Adds the alert's description, one log line per line, up to {@link #MAX_DESCRIPTION_LINES}. */
  private static void appendDescription(StringBuilder logs, String description) {
    int kept = 0;
    int more = 0;
    for (String raw : description.split("\\R")) {
      String line = raw.strip();
      if (line.isEmpty()) continue;
      if (kept == MAX_DESCRIPTION_LINES) {
        more++;
        continue;
      }
      if (line.length() > MAX_LINE_CHARS) line = line.substring(0, MAX_LINE_CHARS) + "…";
      logs.append('\n').append(line);
      kept++;
    }
    if (more > 0) logs.append("\nWARN ").append(more).append(" more description lines not shown");
  }

  private static String tags(JsonNode node) {
    if (!node.isArray()) return "";
    List<String> values = new ArrayList<>();
    for (JsonNode tag : node) {
      if (tag.isValueNode() && !tag.asText("").isBlank()) values.add(tag.asText().strip());
    }
    return String.join(",", values);
  }

  /** Opsgenie sends {@code createdAt} in epoch milliseconds; an ISO-8601 string works too. */
  private static Instant parseTime(JsonNode node) {
    if (node.isIntegralNumber() && node.asLong() > 0) return Instant.ofEpochMilli(node.asLong());
    String value = node.isTextual() ? node.asText() : "";
    if (value.isBlank()) return null;
    try {
      return OffsetDateTime.parse(value).toInstant();
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  /** Keeps a value on one line and short, so it can't add log lines of its own. */
  private static String clean(String value) {
    String oneLine = LINE_BREAKS.matcher(value).replaceAll(" ").trim();
    return oneLine.length() > MAX_VALUE_CHARS
        ? oneLine.substring(0, MAX_VALUE_CHARS) + "…"
        : oneLine;
  }
}
