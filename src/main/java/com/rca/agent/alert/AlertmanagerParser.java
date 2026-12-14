package com.rca.agent.alert;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Turns a Prometheus Alertmanager webhook into an {@link AlertEvent}.
 *
 * <p>Alertmanager sends one notification per alert group. A group that is firing becomes one
 * analysis: each firing alert becomes a log line such as {@code 2026-12-13T10:00:00Z ERROR
 * [HighErrorRate] job=api: 5% of requests fail}, which the log analyzers already understand. A
 * group that has resolved is ignored.
 */
public final class AlertmanagerParser {

  static final String SOURCE = "alertmanager";
  static final int MAX_ALERTS = 50;
  private static final int MAX_VALUE_CHARS = 300;
  private static final int MAX_LABELS_IN_DESCRIPTION = 4;
  private static final Duration LOOKBACK = Duration.ofHours(24);
  private static final Pattern LINE_BREAKS = Pattern.compile("[\\r\\n\\t]+");

  /** Labels that best say where an alert fired, in the order they are shown. */
  private static final List<String> WHERE_LABELS =
      List.of("service", "app", "job", "namespace", "deployment", "pod", "instance", "cluster");

  /** Labels already shown elsewhere in a log line. */
  private static final Set<String> OMITTED_LABELS = Set.of("alertname", "severity");

  private AlertmanagerParser() {}

  /**
   * Parses an Alertmanager webhook.
   *
   * @param payload the webhook JSON
   * @param repo repository to analyze, or {@code null}
   * @param branch branch to analyze, or {@code null}
   * @return the alert, or empty when the group has no firing alerts
   */
  public static Optional<AlertEvent> parse(JsonNode payload, String repo, String branch) {
    if (!"firing".equals(payload.path("status").asText())) return Optional.empty();
    List<JsonNode> firing = new ArrayList<>();
    for (JsonNode alert : payload.path("alerts")) {
      if ("firing".equals(alert.path("status").asText("firing"))) firing.add(alert);
    }
    if (firing.isEmpty()) return Optional.empty();

    JsonNode common = payload.path("commonLabels");
    JsonNode first = firing.get(0);
    String alertName =
        clean(common.path("alertname").asText(first.path("labels").path("alertname").asText("")));
    if (alertName.isBlank()) alertName = "alert";

    List<String> lines = new ArrayList<>();
    Instant earliest = null;
    Instant latest = null;
    for (JsonNode alert : firing) {
      Instant startsAt = parseTime(alert.path("startsAt").asText(null));
      if (startsAt != null) {
        earliest = earliest == null || startsAt.isBefore(earliest) ? startsAt : earliest;
        latest = latest == null || startsAt.isAfter(latest) ? startsAt : latest;
      }
      if (lines.size() < MAX_ALERTS) lines.add(logLine(alert, startsAt, alertName));
    }
    if (firing.size() > MAX_ALERTS) {
      lines.add(
          (latest == null ? Instant.now() : latest)
              + " WARN "
              + (firing.size() - MAX_ALERTS)
              + " more firing alerts not shown");
    }

    return Optional.of(
        new AlertEvent(
            SOURCE,
            description(alertName, firing, common, payload.path("commonAnnotations")),
            String.join("\n", lines),
            repo,
            branch,
            earliest == null
                ? null
                : earliest.minus(LOOKBACK) + " to " + latest.plus(Duration.ofHours(1)),
            link(first, payload),
            null,
            fingerprint(payload.path("groupKey").asText(""), firing)));
  }

  private static String description(
      String alertName, List<JsonNode> firing, JsonNode commonLabels, JsonNode annotations) {
    StringBuilder text = new StringBuilder("Prometheus alert '").append(alertName).append("'");
    text.append(firing.size() == 1 ? " firing" : " firing for " + firing.size() + " targets");
    List<String> where = new ArrayList<>();
    for (String label : WHERE_LABELS) {
      String value = clean(commonLabels.path(label).asText(""));
      if (!value.isBlank() && where.size() < MAX_LABELS_IN_DESCRIPTION) {
        where.add(label + "=" + value);
      }
    }
    if (!where.isEmpty()) text.append(" (").append(String.join(", ", where)).append(")");
    String severity = clean(commonLabels.path("severity").asText(""));
    if (!severity.isBlank()) text.append(", severity ").append(severity);
    String summary = summaryOf(annotations);
    if (summary.isBlank() && firing.size() == 1)
      summary = summaryOf(firing.get(0).path("annotations"));
    if (!summary.isBlank()) text.append(": ").append(summary);
    return text.toString();
  }

  private static String logLine(JsonNode alert, Instant startsAt, String groupAlertName) {
    JsonNode labels = alert.path("labels");
    String name = clean(labels.path("alertname").asText(groupAlertName));
    Map<String, String> shown = new TreeMap<>();
    labels
        .properties()
        .forEach(
            e -> {
              if (!OMITTED_LABELS.contains(e.getKey())) {
                shown.put(clean(e.getKey()), clean(e.getValue().asText("")));
              }
            });
    StringBuilder line =
        new StringBuilder()
            .append(startsAt == null ? Instant.now() : startsAt)
            .append(' ')
            .append(levelOf(labels.path("severity").asText("")))
            .append(" [")
            .append(name)
            .append(']');
    shown.forEach((k, v) -> line.append(' ').append(k).append('=').append(v));
    String summary = summaryOf(alert.path("annotations"));
    if (!summary.isBlank()) line.append(": ").append(summary);
    return line.toString();
  }

  /** The {@code summary} annotation, or else {@code description} or {@code message}. */
  private static String summaryOf(JsonNode annotations) {
    for (String key : List.of("summary", "description", "message")) {
      String value = clean(annotations.path(key).asText(""));
      if (!value.isBlank()) return value;
    }
    return "";
  }

  /** Prefers the alert's own link to the Prometheus graph, else Alertmanager's. */
  private static String link(JsonNode first, JsonNode payload) {
    for (String candidate :
        new String[] {
          first.path("generatorURL").asText(""), payload.path("externalURL").asText("")
        }) {
      String lower = candidate.toLowerCase(Locale.ROOT);
      if (lower.startsWith("https://") || lower.startsWith("http://")) return candidate;
    }
    return null;
  }

  /**
   * The same group with the same firing alerts is a repeat, as when Alertmanager resends a group
   * that is still firing; a new alert joining the group is a new incident.
   */
  private static String fingerprint(String groupKey, List<JsonNode> firing) {
    List<String> ids = new ArrayList<>();
    for (JsonNode alert : firing) {
      String id = alert.path("fingerprint").asText("");
      ids.add(id.isBlank() ? new TreeMap<>(labelMap(alert.path("labels"))).toString() : id);
    }
    ids.sort(null);
    return SOURCE + "|" + groupKey + "|" + String.join(",", ids);
  }

  private static Map<String, String> labelMap(JsonNode labels) {
    Map<String, String> map = new TreeMap<>();
    labels.properties().forEach(e -> map.put(e.getKey(), e.getValue().asText("")));
    return map;
  }

  private static String levelOf(String severity) {
    return switch (severity.toLowerCase(Locale.ROOT)) {
      case "warning", "warn" -> "WARN";
      case "info", "none" -> "INFO";
      default -> "ERROR";
    };
  }

  /** Keeps a label or annotation on one line and short, so it can't add log lines of its own. */
  private static String clean(String value) {
    String oneLine = LINE_BREAKS.matcher(value).replaceAll(" ").trim();
    return oneLine.length() > MAX_VALUE_CHARS
        ? oneLine.substring(0, MAX_VALUE_CHARS) + "…"
        : oneLine;
  }

  private static Instant parseTime(String value) {
    if (value == null || value.isBlank() || value.startsWith("0001-")) return null;
    try {
      return OffsetDateTime.parse(value).toInstant();
    } catch (DateTimeParseException e) {
      return null;
    }
  }
}
