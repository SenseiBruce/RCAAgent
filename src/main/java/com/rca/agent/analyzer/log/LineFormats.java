package com.rca.agent.analyzer.log;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.Month;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.TextStyle;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Log line layouts with a shape of their own, which {@link PlainTextLogParser} reads before its
 * general rules:
 *
 * <ul>
 *   <li>syslog, as in {@code /var/log/syslog}, {@code journalctl} and rsyslog forwarding: RFC 3164
 *       ({@code <11>Dec 22 10:30:00 web1 app[42]: ...}, with or without the priority) and RFC 5424
 *       ({@code <11>1 2026-12-22T10:30:00Z web1 app 42 - - ...}). The level comes from the
 *       priority, or else from a level word in the message
 *   <li>klog, the layout of Kubernetes components and many Go services ({@code E1222
 *       10:30:00.123456 1 controller.go:123] ...}): the letter gives the level
 *   <li>logfmt, as Go's slog, logrus, go-kit and Heroku write it ({@code time=... level=error
 *       msg="..." err="..."}): the other pairs are kept after the message, and {@code \n} in a
 *       quoted value becomes a new line, so a stack trace in it is read as one
 * </ul>
 *
 * <p>Layouts that write no year or zone (RFC 3164 and klog) are read as UTC in the current year, or
 * the year before when that would put them more than a day in the future.
 */
final class LineFormats {

  /** A line read by one of these layouts. */
  record Line(Instant timestamp, String level, String message) {}

  private static final Pattern RFC3164 =
      Pattern.compile(
          "^(?:<(\\d{1,3})>)?([A-Z][a-z]{2}) ([ \\d]?\\d) (\\d{2}):(\\d{2}):(\\d{2})(?:\\.\\d+)? "
              + "(\\S+) ([^\\s:\\[]+(?:\\[[^\\]]*\\])?: ?.*)$");

  private static final Pattern RFC5424 =
      Pattern.compile(
          "^<(\\d{1,3})>1 (\\S+) (\\S+) (\\S+) (\\S+) (\\S+) (-|(?:\\[(?:[^\\]\"]|\"(?:[^\"\\\\]"
              + "|\\\\.)*\")*\\])+)(?: (.*))?$");

  private static final Pattern KLOG =
      Pattern.compile(
          "^([IWEF])(\\d{2})(\\d{2}) (\\d{2}):(\\d{2}):(\\d{2})(?:\\.(\\d{1,9}))?\\s+\\d+ "
              + "([^\\s\\]]+:\\d+\\].*)$");

  private static final Pattern LOGFMT_START = Pattern.compile("^[A-Za-z_][\\w.-]*=\\S");

  /** A level word in a message, in any case, such as {@code ERROR:} or {@code level=error}. */
  private static final Pattern LEVEL_WORD =
      Pattern.compile(
          "(?<![\\w-])(error|err|fatal|critical|crit|panic|warning|warn)(?![\\w-])",
          Pattern.CASE_INSENSITIVE);

  private static final Pattern EPOCH = Pattern.compile("-?\\d{9,19}(?:\\.\\d+)?");

  private static final Set<String> TIME_KEYS = Set.of("time", "ts", "timestamp", "t", "@timestamp");
  private static final Set<String> LEVEL_KEYS = Set.of("level", "lvl", "severity", "loglevel");
  private static final Set<String> MESSAGE_KEYS = Set.of("msg", "message");

  /** Syslog severities 0 to 7. */
  static final List<String> SYSLOG_LEVELS =
      List.of("FATAL", "FATAL", "CRITICAL", "ERROR", "WARN", "INFO", "INFO", "DEBUG");

  private LineFormats() {}

  /**
   * Reads a line in one of these layouts.
   *
   * @param line the line, without leading white space
   * @param clock today's date, for layouts that write no year
   * @param fallback timestamp for a line that has none; may be {@code null} for now
   * @return the line's timestamp, level and message, or {@code null} if it has none of the layouts
   */
  static Line read(String line, Clock clock, Instant fallback) {
    if (line.isEmpty()) return null;
    char first = line.charAt(0);
    if (first == '<') {
      Line syslog = rfc5424(line, fallback);
      return syslog != null ? syslog : rfc3164(line, clock);
    }
    if (first >= 'A' && first <= 'Z') {
      Line known = rfc3164(line, clock);
      if (known == null) known = klog(line, clock);
      if (known != null) return known;
    }
    return logfmt(line, fallback);
  }

  private static Line rfc3164(String line, Clock clock) {
    Matcher m = RFC3164.matcher(line);
    if (!m.matches()) return null;
    Month month = month(m.group(2));
    if (month == null) return null;
    int day = Integer.parseInt(m.group(3).strip());
    LocalTime time = time(m.group(4), m.group(5), m.group(6), null);
    if (time == null) return null;
    Instant timestamp = withYear(month, day, time, clock);
    if (timestamp == null) return null;
    String message = m.group(8);
    return new Line(timestamp, levelOf(m.group(1), message), message);
  }

  private static Line rfc5424(String line, Instant fallback) {
    Matcher m = RFC5424.matcher(line);
    if (!m.matches()) return null;
    Instant timestamp = m.group(2).equals("-") ? null : instant(m.group(2));
    if (timestamp == null) timestamp = fallback != null ? fallback : Instant.now();
    StringBuilder message = new StringBuilder();
    if (!m.group(4).equals("-")) message.append(m.group(4));
    if (!m.group(5).equals("-")) message.append('[').append(m.group(5)).append(']');
    String text = m.group(8) == null ? "" : m.group(8).replace("\uFEFF", "");
    if (!message.isEmpty()) message.append(": ");
    message.append(text);
    return new Line(timestamp, levelOf(m.group(1), text), message.toString());
  }

  private static Line klog(String line, Clock clock) {
    Matcher m = KLOG.matcher(line);
    if (!m.matches()) return null;
    Month month;
    try {
      month = Month.of(Integer.parseInt(m.group(2)));
    } catch (DateTimeException e) {
      return null;
    }
    LocalTime time = time(m.group(4), m.group(5), m.group(6), m.group(7));
    if (time == null) return null;
    Instant timestamp = withYear(month, Integer.parseInt(m.group(3)), time, clock);
    if (timestamp == null) return null;
    String level =
        switch (m.group(1)) {
          case "E" -> "ERROR";
          case "W" -> "WARN";
          case "F" -> "FATAL";
          default -> "INFO";
        };
    return new Line(timestamp, level, m.group(8));
  }

  private static Line logfmt(String line, Instant fallback) {
    if (!LOGFMT_START.matcher(line).find()) return null;
    Map<String, String> pairs = pairs(line);
    if (pairs == null || pairs.size() < 2) return null;
    String time = null;
    String level = null;
    String msg = null;
    StringBuilder rest = new StringBuilder();
    for (Map.Entry<String, String> pair : pairs.entrySet()) {
      String key = pair.getKey().toLowerCase(Locale.ROOT);
      if (time == null && TIME_KEYS.contains(key)) {
        time = pair.getValue();
      } else if (level == null && LEVEL_KEYS.contains(key)) {
        level = pair.getValue();
      } else if (msg == null && MESSAGE_KEYS.contains(key)) {
        msg = pair.getValue();
      } else {
        if (!rest.isEmpty()) rest.append(' ');
        rest.append(pair.getKey()).append('=').append(quoteIfNeeded(pair.getValue()));
      }
    }
    if (level == null && msg == null) return null;
    Instant timestamp = time == null ? null : instant(time);
    if (timestamp == null) timestamp = fallback != null ? fallback : Instant.now();
    String message = msg == null ? rest.toString() : msg;
    if (msg != null && !rest.isEmpty()) {
      int newline = message.indexOf('\n');
      message =
          newline < 0
              ? message + " " + rest
              : message.substring(0, newline) + " " + rest + message.substring(newline);
    }
    String normalized = level == null ? "INFO" : alias(level).toUpperCase(Locale.ROOT);
    return new Line(timestamp, normalized, message);
  }

  /**
   * Splits a logfmt line into its pairs, in order. A key with no {@code =} gets an empty value.
   *
   * @return the pairs, or {@code null} if a quoted value is never closed
   */
  static Map<String, String> pairs(String line) {
    Map<String, String> pairs = new LinkedHashMap<>();
    int i = 0;
    int n = line.length();
    while (i < n) {
      while (i < n && line.charAt(i) == ' ') i++;
      if (i >= n) break;
      int keyStart = i;
      while (i < n && line.charAt(i) != '=' && line.charAt(i) != ' ') i++;
      String key = line.substring(keyStart, i);
      if (i >= n || line.charAt(i) == ' ') {
        pairs.putIfAbsent(key, "");
        continue;
      }
      i++;
      StringBuilder value = new StringBuilder();
      if (i < n && line.charAt(i) == '"') {
        i++;
        boolean closed = false;
        while (i < n) {
          char c = line.charAt(i++);
          if (c == '"') {
            closed = true;
            break;
          }
          if (c == '\\' && i < n) {
            char next = line.charAt(i++);
            value.append(
                switch (next) {
                  case 'n' -> '\n';
                  case 't' -> '\t';
                  case 'r' -> '\r';
                  default -> next;
                });
          } else {
            value.append(c);
          }
        }
        if (!closed) return null;
      } else {
        while (i < n && line.charAt(i) != ' ') value.append(line.charAt(i++));
      }
      pairs.putIfAbsent(key, value.toString());
    }
    return pairs;
  }

  /**
   * Reads a timestamp: ISO-8601 text, or a number of seconds, milliseconds, microseconds or
   * nanoseconds since the epoch, told apart by size.
   *
   * @param text the timestamp
   * @return the instant, or {@code null} if the text is neither
   */
  static Instant instant(String text) {
    String trimmed = text.strip();
    if (EPOCH.matcher(trimmed).matches()) {
      try {
        return fromEpoch(new BigDecimal(trimmed));
      } catch (ArithmeticException | DateTimeException e) {
        return null;
      }
    }
    try {
      return Instant.parse(trimmed);
    } catch (DateTimeException e) {
      try {
        return OffsetDateTime.parse(trimmed).toInstant();
      } catch (DateTimeException ignored) {
        return null;
      }
    }
  }

  /**
   * Reads a number of seconds, milliseconds, microseconds or nanoseconds since the epoch, told
   * apart by size.
   *
   * @param number the number
   * @return the instant
   * @throws ArithmeticException if the number is too large
   */
  static Instant fromEpoch(BigDecimal number) {
    double magnitude = number.abs().doubleValue();
    BigDecimal seconds;
    if (magnitude < 1e11) {
      seconds = number;
    } else if (magnitude < 1e14) {
      seconds = number.movePointLeft(3);
    } else if (magnitude < 1e17) {
      seconds = number.movePointLeft(6);
    } else {
      seconds = number.movePointLeft(9);
    }
    long whole = seconds.setScale(0, RoundingMode.FLOOR).longValueExact();
    long nanos = seconds.subtract(BigDecimal.valueOf(whole)).movePointRight(9).longValue();
    return Instant.ofEpochSecond(whole, nanos);
  }

  /**
   * Returns the usual name for a level that a tool writes in other words, such as {@code err},
   * {@code crit} or zap's {@code dpanic}; other levels are returned as given.
   *
   * @param level the level as written
   * @return {@code ERROR}, {@code CRITICAL} or {@code FATAL} for those words, else {@code level}
   */
  static String alias(String level) {
    return switch (level.strip().toLowerCase(Locale.ROOT)) {
      case "err", "eror" -> "ERROR";
      case "crit" -> "CRITICAL";
      case "panic", "dpanic", "emerg", "emergency", "alert" -> "FATAL";
      case "warning" -> "WARNING";
      default -> level.strip();
    };
  }

  /** The level from a syslog priority, or else from the first level word in the message. */
  private static String levelOf(String priority, String message) {
    if (priority != null) {
      int value = Integer.parseInt(priority);
      if (value <= 191) return SYSLOG_LEVELS.get(value % 8);
    }
    Matcher word = LEVEL_WORD.matcher(message);
    if (word.find()) return alias(word.group(1)).toUpperCase(Locale.ROOT);
    return "INFO";
  }

  private static Month month(String name) {
    for (Month month : Month.values()) {
      if (month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).equals(name)) return month;
    }
    return null;
  }

  private static LocalTime time(String hour, String minute, String second, String fraction) {
    try {
      int nanos = 0;
      if (fraction != null) {
        nanos = Integer.parseInt((fraction + "000000000").substring(0, 9));
      }
      return LocalTime.of(
          Integer.parseInt(hour), Integer.parseInt(minute), Integer.parseInt(second), nanos);
    } catch (DateTimeException e) {
      return null;
    }
  }

  /** Dates without a year: this year, or last year when that would be over a day ahead. */
  private static Instant withYear(Month month, int day, LocalTime time, Clock clock) {
    Instant now = clock.instant();
    int year = LocalDate.ofInstant(now, ZoneOffset.UTC).getYear();
    try {
      Instant guess = LocalDate.of(year, month, day).atTime(time).toInstant(ZoneOffset.UTC);
      if (guess.isAfter(now.plus(Duration.ofDays(1)))) {
        guess = LocalDate.of(year - 1, month, day).atTime(time).toInstant(ZoneOffset.UTC);
      }
      return guess;
    } catch (DateTimeException e) {
      return null;
    }
  }

  private static String quoteIfNeeded(String value) {
    if (value.isEmpty() || value.chars().anyMatch(c -> c == ' ' || c == '"' || c == '=')) {
      return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
    return value;
  }
}
