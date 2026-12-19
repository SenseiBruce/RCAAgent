package com.rca.agent.analyzer.log;

import com.rca.agent.config.RcaProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Service for analyzing log content from files or raw text.
 *
 * <p>Supports multiple log formats through pluggable {@link LogParser} implementations. Provides
 * filtering, summarization, and format detection capabilities.
 */
@Service
public class LogAnalyzerService {

  private static final Logger log = LoggerFactory.getLogger(LogAnalyzerService.class);
  private static final Set<String> ERROR_LEVELS =
      Set.of("ERROR", "FATAL", "CRITICAL", "WARN", "WARNING");

  /** Frames kept from the top of each part of a stack trace in the prompt. */
  static final int TRACE_HEAD = 8;

  /** Frames kept from the bottom of each part of a stack trace in the prompt. */
  static final int TRACE_TAIL = 4;

  private final List<LogParser> parsers;
  private final RcaProperties properties;

  public LogAnalyzerService(List<LogParser> parsers, RcaProperties properties) {
    this.parsers = parsers;
    this.properties = properties;
  }

  /**
   * Reads and analyzes a log file from disk.
   *
   * @param filePath absolute path to the log file
   * @return list of parsed log entries
   * @throws IOException if the file cannot be read
   * @throws IllegalArgumentException if the file exceeds the configured max size
   */
  public List<LogEntry> analyzeFromFile(String filePath) throws IOException {
    Path path = Path.of(filePath);
    long sizeMb = Files.size(path) / (1024 * 1024);
    if (sizeMb > properties.getLog().getMaxFileSizeMb()) {
      throw new IllegalArgumentException("Log file exceeds max size: " + sizeMb + "MB");
    }
    String content = Files.readString(path);
    return analyze(content);
  }

  /**
   * Parses raw log content using the most appropriate parser.
   *
   * @param content raw log text (multi-line)
   * @return list of parsed log entries
   */
  public List<LogEntry> analyze(String content) {
    List<LogEntry> entries = findParser(content).parse(content);
    log.info(
        "Parsed {} log entries, {} errors/warnings",
        entries.size(),
        entries.stream().filter(this::isError).count());
    return entries;
  }

  /**
   * Filters entries to only include errors and warnings.
   *
   * @param entries all log entries
   * @return entries with level ERROR, FATAL, CRITICAL, WARN, or WARNING
   */
  public List<LogEntry> filterErrors(List<LogEntry> entries) {
    return entries.stream().filter(this::isError).toList();
  }

  /**
   * Creates a text summary of log entries suitable for LLM context.
   *
   * <p>Prioritizes error/warning entries. If none exist, includes up to 50 entries. Secrets in the
   * messages are masked unless {@code RCA_REDACT_SECRETS} is {@code false}.
   *
   * @param entries parsed log entries to summarize
   * @return formatted text summary with counts and error details
   */
  public String summarizeForLlm(List<LogEntry> entries) {
    List<LogEntry> errors = filterErrors(entries);
    long errorCount = errors.size();
    List<LogEntry> toDisplay = errors.isEmpty() ? entries.stream().limit(50).toList() : errors;

    StringBuilder sb = new StringBuilder("LOG ANALYSIS:\n");
    sb.append("Total entries: ").append(entries.size()).append("\n");
    sb.append("Errors/Warnings: ").append(errorCount).append("\n\n");
    sb.append("ERROR ENTRIES:\n");
    int masked = 0;
    for (LogEntry e : toDisplay.stream().limit(100).toList()) {
      SecretRedactor.Result message = redactIfEnabled(condenseTrace(e.message()));
      masked += message.count();
      sb.append("[")
          .append(e.timestamp())
          .append("] ")
          .append(e.level())
          .append(" - ")
          .append(message.text())
          .append("\n");
    }
    if (masked > 0) {
      log.info("Masked {} secret(s) in the logs before sending them to the LLM", masked);
    }
    return sb.toString();
  }

  /**
   * Masks secrets in text that goes to the LLM, such as an issue description, unless {@code
   * RCA_REDACT_SECRETS} is {@code false}.
   *
   * @param text the text, may be {@code null}
   * @return the text with secrets masked
   */
  public String redactForLlm(String text) {
    SecretRedactor.Result result = redactIfEnabled(text);
    if (result.count() > 0) {
      log.info("Masked {} secret(s) in the issue description", result.count());
    }
    return result.text();
  }

  private SecretRedactor.Result redactIfEnabled(String text) {
    return properties.getLog().isRedactSecrets()
        ? SecretRedactor.redact(text)
        : new SecretRedactor.Result(text, 0);
  }

  /**
   * Shortens the stack trace in a log message for the prompt. The message's first line and every
   * exception and {@code Caused by:} line are kept; within each part of the trace, the first
   * {@value #TRACE_HEAD} and last {@value #TRACE_TAIL} frames are kept and the ones between are
   * counted.
   *
   * @param message a log message, possibly with its stack trace on the following lines
   * @return the message with long runs of frames shortened
   */
  static String condenseTrace(String message) {
    String[] lines = message.split("\n", -1);
    if (lines.length <= 1 + TRACE_HEAD + TRACE_TAIL) return message;
    StringBuilder sb = new StringBuilder(lines[0]);
    List<String> frames = new ArrayList<>();
    for (int i = 1; i < lines.length; i++) {
      if (PlainTextLogParser.startsTracePart(lines[i])) {
        appendFrames(sb, frames);
        sb.append('\n').append(lines[i]);
      } else {
        frames.add(lines[i]);
      }
    }
    appendFrames(sb, frames);
    return sb.toString();
  }

  private static void appendFrames(StringBuilder sb, List<String> frames) {
    int omitted = frames.size() - TRACE_HEAD - TRACE_TAIL;
    for (int i = 0; i < frames.size(); i++) {
      if (omitted > 0 && i >= TRACE_HEAD && i < TRACE_HEAD + omitted) {
        if (i == TRACE_HEAD) {
          sb.append("\n    ... (").append(omitted).append(" frames left out)");
        }
        continue;
      }
      sb.append('\n').append(frames.get(i));
    }
    frames.clear();
  }

  private LogParser findParser(String content) {
    return parsers.stream()
        .filter(p -> !(p instanceof PlainTextLogParser))
        .filter(p -> p.canParse(content))
        .findFirst()
        .orElseGet(
            () ->
                parsers.stream()
                    .filter(p -> p instanceof PlainTextLogParser)
                    .findFirst()
                    .orElseThrow());
  }

  private boolean isError(LogEntry entry) {
    return ERROR_LEVELS.contains(entry.level().toUpperCase());
  }
}
