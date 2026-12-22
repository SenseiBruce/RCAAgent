package com.rca.agent.analyzer.log;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LineFormatsTest {

  private static final Clock DEC_22 =
      Clock.fixed(Instant.parse("2026-12-22T12:00:00Z"), ZoneOffset.UTC);

  private final PlainTextLogParser parser = new PlainTextLogParser(DEC_22);

  @Test
  void syslog_takesTheLevelFromThePriority() {
    LogEntry entry = only("<11>Dec 22 10:30:00 web1 checkout[42]: payment failed: timeout");

    assertThat(entry.timestamp()).isEqualTo(Instant.parse("2026-12-22T10:30:00Z"));
    assertThat(entry.level()).isEqualTo("ERROR");
    assertThat(entry.message()).isEqualTo("checkout[42]: payment failed: timeout");
  }

  @Test
  void syslog_withoutPriority_takesTheLevelFromTheMessage() {
    String content =
        """
                Dec 22 10:30:00 web1 app[7]: ERROR db down
                Dec  2 10:30:00 web1 kernel: Out of memory: Killed process 123
                Dec 22 10:31:00 web1 app[7]: warning: retrying
                """;

    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).extracting(LogEntry::level).containsExactly("ERROR", "INFO", "WARNING");
    assertThat(entries.get(1).timestamp()).isEqualTo(Instant.parse("2026-12-02T10:30:00Z"));
    assertThat(entries.get(1).message()).isEqualTo("kernel: Out of memory: Killed process 123");
  }

  @Test
  void syslog_dateLaterThanTomorrow_isLastYear() {
    assertThat(only("Dec 31 23:59:59 web1 cron[9]: job done").timestamp())
        .isEqualTo(Instant.parse("2025-12-31T23:59:59Z"));
    assertThat(only("Dec 23 10:00:00 web1 cron[9]: job done").timestamp())
        .isEqualTo(Instant.parse("2026-12-23T10:00:00Z"));
  }

  @Test
  void syslogRfc5424_readsTimestampAppAndMessage() {
    LogEntry entry =
        only(
            "<163>1 2026-12-22T10:30:00.003Z web1 checkout 42 ID47"
                + " [meta@32473 note=\"a ] b\" x=\"1\"] \uFEFFDB pool exhausted");

    assertThat(entry.timestamp()).isEqualTo(Instant.parse("2026-12-22T10:30:00.003Z"));
    assertThat(entry.level()).isEqualTo("ERROR");
    assertThat(entry.message()).isEqualTo("checkout[42]: DB pool exhausted");
  }

  @Test
  void syslogRfc5424_withoutTimestamp_inheritsThePreviousOne() {
    String content =
        """
                <14>1 2026-12-22T10:30:00Z web1 app - - - started
                <12>1 - web1 app - - - disk almost full
                """;

    List<LogEntry> entries = parser.parse(content);

    assertThat(entries.get(1).timestamp()).isEqualTo(Instant.parse("2026-12-22T10:30:00Z"));
    assertThat(entries.get(1).level()).isEqualTo("WARN");
    assertThat(entries.get(1).message()).isEqualTo("app: disk almost full");
  }

  @Test
  void klog_takesTheLevelFromTheLetterAndKeepsTheFile() {
    String content =
        """
                I1222 10:29:59.000001       1 leaderelection.go:250] attempting to acquire lease
                W1222 10:30:00.5    77 reflector.go:9] watch closed
                E1222 10:30:01.123456       1 controller.go:123] sync failed: conflict
                F1222 10:30:02.000000       1 main.go:40] cannot start
                """;

    List<LogEntry> entries = parser.parse(content);

    assertThat(entries)
        .extracting(LogEntry::level)
        .containsExactly("INFO", "WARN", "ERROR", "FATAL");
    assertThat(entries.get(1).timestamp()).isEqualTo(Instant.parse("2026-12-22T10:30:00.500Z"));
    assertThat(entries.get(2).message()).isEqualTo("controller.go:123] sync failed: conflict");
  }

  @Test
  void logfmt_readsTimeLevelAndMessage_andKeepsTheOtherPairs() {
    LogEntry entry =
        only(
            "time=2026-12-22T10:30:00Z level=error msg=\"db timeout\""
                + " err=\"context deadline exceeded\" caller=db.go:42");

    assertThat(entry.timestamp()).isEqualTo(Instant.parse("2026-12-22T10:30:00Z"));
    assertThat(entry.level()).isEqualTo("ERROR");
    assertThat(entry.message())
        .isEqualTo("db timeout err=\"context deadline exceeded\" caller=db.go:42");
  }

  @Test
  void logfmt_epochTimeAndOtherLevelNames() {
    LogEntry entry = only("ts=1766399400.5 lvl=eror msg=slow duration=3s");

    assertThat(entry.timestamp()).isEqualTo(Instant.parse("2025-12-22T10:30:00.500Z"));
    assertThat(entry.level()).isEqualTo("ERROR");
    assertThat(entry.message()).isEqualTo("slow duration=3s");
  }

  @Test
  void logfmt_newLinesInAQuotedValueBecomeATrace() {
    LogEntry entry =
        only(
            "level=error msg=\"panic: boom\\ngoroutine 1 [running]:\\n\\t/app/main.go:12\""
                + " service=api");

    assertThat(entry.message())
        .isEqualTo("panic: boom service=api\ngoroutine 1 [running]:\n\t/app/main.go:12");
  }

  @Test
  void logfmt_needsALevelOrAMessage() {
    assertThat(only("status=500 path=/checkout").level()).isEqualTo("INFO");
    assertThat(only("status=500 path=/checkout").message()).isEqualTo("status=500 path=/checkout");
    assertThat(only("level=warn status=500").message()).isEqualTo("status=500");
  }

  @Test
  void pairs_handlesQuotesEscapesAndBareKeys() {
    Map<String, String> pairs = LineFormats.pairs("a=1 b=\"x \\\"q\\\" y\" flag c=");

    assertThat(pairs.keySet()).containsExactly("a", "b", "flag", "c");
    assertThat(pairs.values()).containsExactly("1", "x \"q\" y", "", "");
    assertThat(LineFormats.pairs("a=1 b=\"never closed")).isNull();
  }

  @Test
  void instant_readsIsoAndEveryEpochUnit() {
    Instant expected = Instant.parse("2023-11-14T22:13:20Z");

    assertThat(LineFormats.instant("1700000000")).isEqualTo(expected);
    assertThat(LineFormats.instant("1700000000000")).isEqualTo(expected);
    assertThat(LineFormats.instant("1700000000000000")).isEqualTo(expected);
    assertThat(LineFormats.instant("1700000000000000000")).isEqualTo(expected);
    assertThat(LineFormats.instant("1700000000.25")).isEqualTo(expected.plusMillis(250));
    assertThat(LineFormats.instant("2023-11-15T03:43:20+05:30")).isEqualTo(expected);
    assertThat(LineFormats.instant("yesterday")).isNull();
  }

  @Test
  void alias_namesLevelsTheUsualWay() {
    assertThat(LineFormats.alias("err")).isEqualTo("ERROR");
    assertThat(LineFormats.alias("CRIT")).isEqualTo("CRITICAL");
    assertThat(LineFormats.alias("dpanic")).isEqualTo("FATAL");
    assertThat(LineFormats.alias("Warn")).isEqualTo("Warn");
  }

  @Test
  void ordinaryLinesAreLeftToTheUsualRules() {
    String content =
        """
                INFO: Starting
                [ERROR] Maven failed
                report=ready
                """;

    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).extracting(LogEntry::level).containsExactly("INFO", "ERROR", "INFO");
    assertThat(entries.get(2).message()).isEqualTo("report=ready");
  }

  private LogEntry only(String line) {
    List<LogEntry> entries = parser.parse(line);
    assertThat(entries).hasSize(1);
    return entries.getFirst();
  }
}
