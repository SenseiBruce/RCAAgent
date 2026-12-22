package com.rca.agent.analyzer.log;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Parser for structured JSON log formats.
 *
 * <p>Handles log files where each line is a JSON object with fields like {@code timestamp}, {@code
 * level}, {@code message}, etc. Supports common field name variations (e.g., {@code @timestamp},
 * {@code severity}, {@code msg}), and the layouts of common tools:
 *
 * <ul>
 *   <li>Docker's json-file logs ({@code {"log": "...", "stream": "stderr", "time": "..."}}): the
 *       level and message are read from the logged line, and stack trace lines, which Docker writes
 *       as records of their own, are added to the entry they belong to
 *   <li>pino and bunyan's numeric levels (30 info, 40 warn, 50 error, 60 fatal) and epoch times in
 *       seconds, milliseconds, microseconds or nanoseconds, as zap's {@code ts} and journald's
 *       {@code __REALTIME_TIMESTAMP} write them
 *   <li>journald's {@code journalctl -o json} ({@code MESSAGE}, {@code PRIORITY}), Google Cloud's
 *       {@code textPayload}, structlog's {@code event} and Elastic Common Schema's {@code
 *       log.level}
 *   <li>level names such as {@code err}, {@code crit} and {@code panic}, read as {@code ERROR},
 *       {@code CRITICAL} and {@code FATAL}
 * </ul>
 */
@Order(10)
@Component
public class JsonLogParser implements LogParser {

  private static final Logger log = LoggerFactory.getLogger(JsonLogParser.class);
  private final ObjectMapper objectMapper = new ObjectMapper();

  /** Fields that hold an entry's stack trace, as paths into the JSON object. */
  private static final List<List<String>> TRACE_FIELDS =
      List.of(
          List.of("stack_trace"),
          List.of("stackTrace"),
          List.of("exc_info"),
          List.of("exception"),
          List.of("error.stack_trace"),
          List.of("error", "stack_trace"),
          List.of("err", "stack"),
          List.of("error", "stack"),
          List.of("stacktrace"),
          List.of("stack"));

  private static final List<String> TIMESTAMP_FIELDS =
      List.of("timestamp", "@timestamp", "time", "datetime", "ts", "__REALTIME_TIMESTAMP");

  private static final List<String> LEVEL_FIELDS =
      List.of("level", "severity", "log_level", "levelname", "lvl", "log.level", "PRIORITY");

  private static final List<String> MESSAGE_FIELDS =
      List.of("message", "msg", "error", "MESSAGE", "textPayload", "event");

  private static final List<String> SOURCE_FIELDS =
      List.of(
          "logger",
          "source",
          "class",
          "logger_name",
          "loggerName",
          "log.logger",
          "caller",
          "SYSLOG_IDENTIFIER");

  private final PlainTextLogParser lineParser = new PlainTextLogParser();

  @Override
  public boolean canParse(String content) {
    String trimmed = content.trim();
    return trimmed.startsWith("{") || trimmed.startsWith("[");
  }

  @Override
  public List<LogEntry> parse(String content) {
    List<LogEntry> entries = new ArrayList<>();
    String[] lines = content.split("\n");

    for (String line : lines) {
      String trimmed = line.trim();
      if (trimmed.isEmpty() || !trimmed.startsWith("{")) continue;
      JsonNode node;
      try {
        node = objectMapper.readTree(trimmed);
      } catch (Exception e) {
        log.debug("Skipping non-JSON line: {}", trimmed);
        continue;
      }
      if (node == null || !node.isObject()) continue;
      String level = extractLevel(node);
      String message = extractField(node, MESSAGE_FIELDS);
      if (message.isEmpty() && level.isEmpty() && node.path("log").isTextual()) {
        // Docker's json-file driver: one record per line written, the line under "log".
        String text = stripLineEnd(node.path("log").asText());
        if (!entries.isEmpty() && PlainTextLogParser.continuesTrace(text, entries.getLast())) {
          entries.set(entries.size() - 1, fold(entries.getLast(), text));
          continue;
        }
        List<LogEntry> inner = lineParser.parse(text);
        level = inner.size() == 1 ? inner.getFirst().level() : "";
        message = inner.size() == 1 ? inner.getFirst().message() : text;
      }
      message = withStackTrace(message, node);
      Instant timestamp = extractTimestamp(node);
      String source = extractField(node, SOURCE_FIELDS);
      entries.add(new LogEntry(timestamp, level, message, source, extractMetadata(node)));
    }
    return entries;
  }

  private static String stripLineEnd(String text) {
    return text.replaceFirst("\\r?\\n$", "");
  }

  private static LogEntry fold(LogEntry e, String line) {
    String message = e.message().isEmpty() ? line : e.message() + "\n" + line;
    return new LogEntry(e.timestamp(), e.level(), message, e.source(), e.metadata());
  }

  private Instant extractTimestamp(JsonNode node) {
    for (String field : TIMESTAMP_FIELDS) {
      JsonNode value = node.get(field);
      if (value == null) continue;
      Instant instant = toInstant(value);
      if (instant != null) return instant;
    }
    return Instant.now();
  }

  /** Reads a timestamp: ISO-8601 text, or seconds to nanoseconds since the epoch. */
  private static Instant toInstant(JsonNode value) {
    if (!value.isNumber()) return LineFormats.instant(value.asText());
    try {
      return LineFormats.fromEpoch(value.decimalValue());
    } catch (ArithmeticException | DateTimeException e) {
      return null;
    }
  }

  /** Reads the level, turning pino's and journald's numbers and other names into the usual ones. */
  private static String extractLevel(JsonNode node) {
    for (String field : LEVEL_FIELDS) {
      JsonNode value = node.get(field);
      if (value == null || value.isContainerNode() || value.isNull()) continue;
      String text = value.asText().strip();
      if (text.isEmpty()) continue;
      if (field.equals("PRIORITY") && text.matches("[0-7]")) {
        return LineFormats.SYSLOG_LEVELS.get(Integer.parseInt(text));
      }
      if (value.isNumber()) return pinoLevel(value.asInt());
      return LineFormats.alias(text);
    }
    return "";
  }

  private static String pinoLevel(int level) {
    if (level <= 10) return "TRACE";
    if (level <= 20) return "DEBUG";
    if (level <= 30) return "INFO";
    if (level <= 40) return "WARN";
    if (level <= 50) return "ERROR";
    return "FATAL";
  }

  private static String extractField(JsonNode node, List<String> candidates) {
    for (String field : candidates) {
      JsonNode value = node.get(field);
      if (value == null || value.isContainerNode() || value.isNull()) continue;
      String text = value.asText();
      if (!text.isBlank()) return text;
    }
    return "";
  }

  /**
   * Adds the entry's stack trace to its message, so that it reaches the prompt and its file
   * references are found. Logback's and Log4j's JSON encoders, Elastic Common Schema, pino, zap and
   * python-json-logger each keep it in a field of their own.
   */
  private String withStackTrace(String message, JsonNode node) {
    String trace = "";
    for (List<String> path : TRACE_FIELDS) {
      JsonNode candidate = node;
      for (String field : path) {
        candidate = candidate.path(field);
      }
      if (candidate.isTextual() && !candidate.asText().isBlank()) {
        trace = candidate.asText().strip();
        break;
      }
    }
    if (trace.isEmpty() || message.contains(trace)) return message;
    return message.isBlank() ? trace : message + "\n" + trace;
  }

  private Map<String, String> extractMetadata(JsonNode node) {
    Map<String, String> metadata = new HashMap<>();
    node.fields()
        .forEachRemaining(entry -> metadata.put(entry.getKey(), entry.getValue().asText()));
    return metadata;
  }
}
