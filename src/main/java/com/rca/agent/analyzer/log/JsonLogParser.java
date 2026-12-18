package com.rca.agent.analyzer.log;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
 * {@code severity}, {@code msg}).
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
          List.of("error", "stack"));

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
      try {
        JsonNode node = objectMapper.readTree(trimmed);
        entries.add(
            new LogEntry(
                extractTimestamp(node),
                extractField(node, "level", "severity", "log_level"),
                withStackTrace(extractField(node, "message", "msg", "error"), node),
                extractField(node, "logger", "source", "class"),
                extractMetadata(node)));
      } catch (Exception e) {
        log.debug("Skipping non-JSON line: {}", trimmed);
      }
    }
    return entries;
  }

  private Instant extractTimestamp(JsonNode node) {
    for (String field : List.of("timestamp", "@timestamp", "time", "datetime")) {
      if (node.has(field)) {
        try {
          return Instant.parse(node.get(field).asText());
        } catch (Exception ignored) {
        }
      }
    }
    return Instant.now();
  }

  private String extractField(JsonNode node, String... candidates) {
    for (String field : candidates) {
      if (node.has(field)) return node.get(field).asText();
    }
    return "";
  }

  /**
   * Adds the entry's stack trace to its message, so that it reaches the prompt and its file
   * references are found. Logback's and Log4j's JSON encoders, Elastic Common Schema, pino and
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
