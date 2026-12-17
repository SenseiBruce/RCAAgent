package com.rca.agent.alert;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * Turns a plain JSON alert into an {@link AlertEvent}, for monitoring tools that have no webhook of
 * their own here but can send a custom JSON body, such as Datadog, Grafana or a script.
 *
 * <p>The body needs a {@code title}; everything else is optional: {@code description}, {@code
 * severity}, {@code service}, {@code logs} (a string or an array of lines), {@code repo}, {@code
 * branch}, {@code startedAt} (ISO-8601), {@code url} and {@code id}, which tells repeats apart.
 */
public final class GenericAlertParser {

  static final String SOURCE = "generic";
  static final int MAX_LOG_LINES = 500;
  static final int MAX_LOG_CHARS = 200_000;
  private static final int MAX_VALUE_CHARS = 300;
  private static final int MAX_DESCRIPTION_CHARS = 2000;
  private static final Duration LOOKBACK = Duration.ofHours(24);
  private static final Pattern LINE_BREAKS = Pattern.compile("[\\r\\n\\t]+");

  private GenericAlertParser() {}

  /**
   * Parses a generic alert.
   *
   * @param payload the webhook JSON
   * @param defaultRepo repository to analyze when the alert names none, or {@code null}
   * @param defaultBranch branch to analyze when the alert names none, or {@code null}
   * @return the alert, or empty when it has no title
   */
  public static Optional<AlertEvent> parse(
      JsonNode payload, String defaultRepo, String defaultBranch) {
    String title = clean(text(payload, "title"), MAX_VALUE_CHARS);
    if (title.isBlank()) return Optional.empty();
    String details = clean(text(payload, "description"), MAX_DESCRIPTION_CHARS);
    String severity = clean(text(payload, "severity"), MAX_VALUE_CHARS);
    String service = clean(text(payload, "service"), MAX_VALUE_CHARS);
    String repo = clean(text(payload, "repo"), MAX_VALUE_CHARS);
    String branch = clean(text(payload, "branch"), MAX_VALUE_CHARS);
    String id = clean(text(payload, "id"), MAX_VALUE_CHARS);
    Instant startedAt = parseTime(text(payload, "startedAt"));

    String logs = logs(payload.path("logs"));
    if (logs.isBlank()) logs = logLine(startedAt, severity, title, service, details);

    return Optional.of(
        new AlertEvent(
            SOURCE,
            description(title, service, severity, details),
            logs,
            repo.isBlank() ? defaultRepo : repo,
            branch.isBlank() ? (repo.isBlank() ? defaultBranch : null) : branch,
            startedAt == null
                ? null
                : startedAt.minus(LOOKBACK) + " to " + startedAt.plus(Duration.ofHours(1)),
            link(text(payload, "url")),
            null,
            id.isBlank() ? null : SOURCE + "|" + id));
  }

  private static String description(String title, String service, String severity, String details) {
    StringBuilder text = new StringBuilder("Alert '").append(title).append("'");
    List<String> where = new ArrayList<>();
    if (!service.isBlank()) where.add("service " + service);
    if (!severity.isBlank()) where.add("severity " + severity);
    if (!where.isEmpty()) text.append(" (").append(String.join(", ", where)).append(")");
    if (!details.isBlank()) text.append(": ").append(details);
    return text.toString();
  }

  /** One log line standing in for the alert, when it brings no logs of its own. */
  private static String logLine(
      Instant at, String severity, String title, String service, String details) {
    StringBuilder line =
        new StringBuilder()
            .append(at == null ? Instant.now() : at)
            .append(' ')
            .append(levelOf(severity))
            .append(" [")
            .append(title)
            .append(']');
    if (!service.isBlank()) line.append(" service=").append(service);
    if (!details.isBlank()) line.append(": ").append(details);
    return line.toString();
  }

  /**
   * The alert's own log lines, capped in count and size. Lines are read one at a time, so a body
   * with millions of short lines isn't split into millions of strings first.
   */
  private static String logs(JsonNode node) {
    Stream<String> lines;
    if (node.isArray()) {
      lines =
          StreamSupport.stream(node.spliterator(), false)
              .filter(JsonNode::isValueNode)
              .flatMap(line -> line.asText("").lines());
    } else if (node.isValueNode() && !node.isNull()) {
      lines = node.asText("").lines();
    } else {
      return "";
    }
    StringBuilder text = new StringBuilder();
    int kept = 0;
    long more = 0;
    Iterator<String> it = lines.filter(line -> !line.isBlank()).iterator();
    while (it.hasNext()) {
      String line = it.next();
      boolean fits = text.length() + line.length() + 1 <= MAX_LOG_CHARS;
      if (more == 0 && kept < MAX_LOG_LINES && fits) {
        if (kept > 0) text.append('\n');
        text.append(line);
        kept++;
      } else {
        more++;
      }
    }
    if (more > 0) {
      text.append('\n').append(Instant.now()).append(" WARN ");
      text.append(more).append(" more log lines not shown");
    }
    return text.toString();
  }

  private static String text(JsonNode payload, String field) {
    JsonNode node = payload.path(field);
    return node.isValueNode() && !node.isNull() ? node.asText("") : "";
  }

  private static String levelOf(String severity) {
    return switch (severity.toLowerCase(Locale.ROOT)) {
      case "warning", "warn", "medium", "low" -> "WARN";
      case "info", "none" -> "INFO";
      default -> "ERROR";
    };
  }

  private static String link(String candidate) {
    String trimmed = candidate.strip();
    String lower = trimmed.toLowerCase(Locale.ROOT);
    return lower.startsWith("https://") || lower.startsWith("http://") ? trimmed : null;
  }

  /** Keeps a value on one line and short, so it can't add log lines of its own. */
  private static String clean(String value, int max) {
    String oneLine = LINE_BREAKS.matcher(value).replaceAll(" ").trim();
    return oneLine.length() > max ? oneLine.substring(0, max) + "…" : oneLine;
  }

  private static Instant parseTime(String value) {
    if (value == null || value.isBlank()) return null;
    try {
      return OffsetDateTime.parse(value.strip()).toInstant();
    } catch (DateTimeParseException e) {
      return null;
    }
  }
}
