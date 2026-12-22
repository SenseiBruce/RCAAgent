package com.rca.agent.analyzer.log;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Fallback parser for unstructured plaintext log formats.
 *
 * <p>A line that starts with a timestamp starts a new entry. Its level is the word right after the
 * timestamp ({@code 2024-01-15T10:30:00Z ERROR ...}), or else the first upper-case level word
 * further along ({@code 2024-01-15 10:30:00,123 [main] ERROR ...}, {@code ... - app.db - ERROR -
 * ...}). Timestamps may use a space or {@code T}, a dot or a comma before the fraction, and {@code
 * Z} or an offset; one without a zone is read as UTC. A line that starts with a level and no
 * timestamp, such as Maven's {@code [ERROR] ...}, gets that level.
 *
 * <p>Stack traces stay with the line that logged them: indented lines, {@code at ...} frames,
 * {@code Caused by:} and {@code ... 12 more} lines, and an exception line or a Python {@code
 * Traceback} right after an error or warning are added to that entry's message, one per line. An
 * exception or traceback with no error line before it starts an ERROR entry of its own. A line with
 * no timestamp takes the timestamp of the entry before it, so a pasted stack trace doesn't stretch
 * the analysis time window to now. This parser always returns {@code true} for {@link
 * #canParse(String)} as it serves as the fallback when no other parser matches.
 *
 * <p>Syslog, klog and logfmt lines are read by their own layout first (see {@link LineFormats}),
 * and the {@code stdout F} or {@code stderr F} that Kubernetes' container runtime writes after the
 * timestamp in node log files is taken off, so the logged line underneath is read as usual.
 */
@Component
public class PlainTextLogParser implements LogParser {

  private static final String LEVELS =
      "DEBUG|TRACE|INFO|NOTICE|WARNING|WARN|ERROR|SEVERE|FATAL|CRITICAL";

  private static final Pattern TIMESTAMP =
      Pattern.compile(
          "^\\[?(\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}(?:[.,]\\d+)?"
              + "(?:\\s?(?:Z|[+-]\\d{2}:?\\d{2}))?)]?(?=\\s|$)");

  /** Level written right after the timestamp, in any case, optionally in brackets. */
  private static final Pattern LEADING_LEVEL =
      Pattern.compile(
          "^\\s+\\[?(" + LEVELS + ")]?(?![\\w-])\\s*(.*)$",
          Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

  /** Upper-case level word further along the line, such as after a thread or logger name. */
  private static final Pattern LATER_LEVEL =
      Pattern.compile("(?<![\\w-])(?:\\w+\\.)?(" + LEVELS + ")(?![\\w-])[\\]:|\\s-]*(.*)$");

  /** Level at the very start of a line with no timestamp, such as Maven's {@code [ERROR] ...}. */
  private static final Pattern LEVEL_FIRST =
      Pattern.compile("^(?:\\[(" + LEVELS + ")]|(" + LEVELS + "):?)(?:\\s+(.*))?$");

  private static final Pattern FRAME_LINE =
      Pattern.compile(
          "^(?:\\s+\\S.*|at \\S.*|Caused by: .*|Suppressed: .*|File \".*\", line \\d+.*"
              + "|\\.\\.\\. \\d+ (?:more|common frames omitted)|goroutine \\d+ \\[.*)$");

  private static final Pattern EXCEPTION_LINE =
      Pattern.compile(
          "^(?:(?:[a-zA-Z_$][\\w$]*\\.)*[A-Z][\\w$]*(?:Exception|Error|Throwable)(?::.*)?"
              + "|Exception in thread .*|Traceback \\(most recent call last\\):?"
              + "|During handling of the above exception.*"
              + "|The above exception was the direct cause.*|panic: .*)$");

  /** Stream and tag that the container runtime (CRI) writes after its timestamp. */
  private static final Pattern CRI = Pattern.compile("^\\s(?:stdout|stderr) [FP](?: (.*))?$");

  private static final Set<String> ERROR_LEVELS =
      Set.of("ERROR", "FATAL", "CRITICAL", "WARN", "WARNING");

  /** Stack trace lines kept in one entry; any more are counted instead. */
  static final int MAX_FOLDED_LINES = 400;

  private final Clock clock;

  public PlainTextLogParser() {
    this(Clock.systemUTC());
  }

  /**
   * Creates a parser whose clock gives the year to dates written without one.
   *
   * @param clock today's date
   */
  PlainTextLogParser(Clock clock) {
    this.clock = clock;
  }

  @Override
  public boolean canParse(String content) {
    return true; // Fallback parser
  }

  @Override
  public List<LogEntry> parse(String content) {
    List<Draft> drafts = new ArrayList<>();
    for (String raw : content.split("\r?\n")) {
      if (raw.isBlank()) continue;
      Draft previous = drafts.isEmpty() ? null : drafts.getLast();
      Draft next = readLine(raw.stripTrailing(), previous, null);
      if (next != null) drafts.add(next);
    }
    return drafts.stream().map(Draft::toEntry).toList();
  }

  /**
   * Whether a stack trace line starts a new part of the trace: an exception, a {@code Caused by:}
   * or a Python traceback.
   *
   * @param line one line of a stack trace
   * @return {@code true} if the line heads a part of the trace rather than being a frame
   */
  static boolean startsTracePart(String line) {
    String trimmed = line.trim();
    return trimmed.startsWith("Caused by: ")
        || trimmed.startsWith("Suppressed: ")
        || EXCEPTION_LINE.matcher(trimmed).matches();
  }

  /**
   * Whether a line that came on its own, such as a Docker log record, belongs to the stack trace of
   * the entry before it: a frame, or an exception right after an error or a trace.
   *
   * @param line the line
   * @param previous the entry before it
   * @return {@code true} if the line should be added to {@code previous}
   */
  static boolean continuesTrace(String line, LogEntry previous) {
    if (FRAME_LINE.matcher(line).matches()) return true;
    return EXCEPTION_LINE.matcher(line.trim()).matches()
        && (previous.message().contains("\n")
            || ERROR_LEVELS.contains(previous.level().toUpperCase(Locale.ROOT)));
  }

  /**
   * Reads one line: returns a new entry, or {@code null} when it was added to {@code previous}.
   * {@code timeHint}, when not {@code null}, is the timestamp for a line that has none of its own.
   */
  private Draft readLine(String line, Draft previous, Instant timeHint) {
    Instant inherited = timeHint != null ? timeHint : previous != null ? previous.timestamp : null;
    String head = line.stripLeading();
    LineFormats.Line known = LineFormats.read(head, clock, inherited);
    if (known != null) return new Draft(known.timestamp(), known.level(), known.message());
    Matcher ts = TIMESTAMP.matcher(head);
    if (ts.find()) {
      Instant timestamp = parseTimestamp(ts.group(1), inherited);
      String rest = head.substring(ts.end());
      Matcher cri = CRI.matcher(rest);
      if (cri.matches()) {
        String logged = cri.group(1) == null ? "" : cri.group(1).stripTrailing();
        return logged.isBlank() ? null : readLine(logged, previous, timestamp);
      }
      Matcher leading = LEADING_LEVEL.matcher(rest);
      if (leading.matches()) {
        return new Draft(timestamp, normalize(leading.group(1)), leading.group(2).trim());
      }
      // Tools such as GitHub Actions put a timestamp in front of every line, frames included.
      String original = rest.isEmpty() ? rest : rest.substring(1);
      if (previous != null && continues(original.strip(), previous)) {
        previous.fold(original);
        return null;
      }
      Matcher later = LATER_LEVEL.matcher(rest);
      if (later.find() && later.start() <= 120) {
        return new Draft(timestamp, normalize(later.group(1)), later.group(2).trim());
      }
      return new Draft(timestamp, "INFO", rest.trim());
    }

    Instant timestamp = inherited != null ? inherited : Instant.now();
    Matcher levelFirst = LEVEL_FIRST.matcher(head);
    if (levelFirst.matches()) {
      String level = levelFirst.group(1) != null ? levelFirst.group(1) : levelFirst.group(2);
      String message = levelFirst.group(3) != null ? levelFirst.group(3).trim() : "";
      return new Draft(timestamp, normalize(level), message);
    }
    if (previous != null && continues(line, previous)) {
      previous.fold(line);
      return null;
    }
    String level = EXCEPTION_LINE.matcher(head).matches() ? "ERROR" : "INFO";
    return new Draft(timestamp, level, head);
  }

  /** Whether a line without a timestamp or level belongs to the stack trace of {@code previous}. */
  private static boolean continues(String line, Draft previous) {
    if (FRAME_LINE.matcher(line).matches()) return true;
    return EXCEPTION_LINE.matcher(line.trim()).matches()
        && (previous.hasFolded() || ERROR_LEVELS.contains(previous.level));
  }

  private static Instant parseTimestamp(String text, Instant fallback) {
    String iso = text.replace(',', '.');
    iso = iso.substring(0, 10) + "T" + iso.substring(11);
    iso = iso.replaceFirst("\\s(?=[Z+-])", "");
    if (!iso.endsWith("Z") && iso.indexOf('+', 19) < 0 && iso.indexOf('-', 19) < 0) {
      iso = iso + "Z";
    }
    iso = iso.replaceFirst("([+-]\\d{2})(\\d{2})$", "$1:$2");
    try {
      return OffsetDateTime.parse(iso).toInstant();
    } catch (DateTimeException e) {
      return fallback != null ? fallback : Instant.now();
    }
  }

  private static String normalize(String level) {
    String upper = level.toUpperCase();
    return upper.equals("SEVERE") ? "ERROR" : upper;
  }

  /** An entry being read, which the following lines of its stack trace are added to. */
  private static final class Draft {
    private final Instant timestamp;
    private final String level;
    private final StringBuilder message;
    private int folded;
    private int dropped;

    Draft(Instant timestamp, String level, String message) {
      this.timestamp = timestamp;
      this.level = level;
      this.message = new StringBuilder(message);
    }

    boolean hasFolded() {
      return folded > 0;
    }

    void fold(String line) {
      if (folded >= MAX_FOLDED_LINES) {
        dropped++;
        return;
      }
      folded++;
      if (!message.isEmpty()) message.append('\n');
      message.append(line);
    }

    LogEntry toEntry() {
      if (dropped > 0) {
        message.append("\n    ... (").append(dropped).append(" more lines not kept)");
      }
      return new LogEntry(timestamp, level, message.toString(), "", Map.of());
    }
  }
}
