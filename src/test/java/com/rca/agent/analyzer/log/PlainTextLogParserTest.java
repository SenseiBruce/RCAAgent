package com.rca.agent.analyzer.log;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PlainTextLogParserTest {

  private PlainTextLogParser parser;

  @BeforeEach
  void setUp() {
    parser = new PlainTextLogParser();
  }

  @Test
  void canParse_alwaysReturnsTrue() {
    assertThat(parser.canParse("anything")).isTrue();
    assertThat(parser.canParse("")).isTrue();
    assertThat(parser.canParse("{json}")).isTrue();
  }

  @Test
  void parse_standardLogFormat_parsesCorrectly() {
    String content = "2024-01-15T10:30:00Z ERROR - NullPointerException at UserService.java:42";
    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).hasSize(1);
    assertThat(entries.get(0).level()).isEqualTo("ERROR");
    assertThat(entries.get(0).timestamp()).isEqualTo(Instant.parse("2024-01-15T10:30:00Z"));
    assertThat(entries.get(0).message()).contains("NullPointerException");
  }

  @Test
  void parse_withoutZ_appendsZ() {
    String content = "2024-01-15T10:30:00 ERROR something happened";
    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).hasSize(1);
    assertThat(entries.get(0).timestamp()).isEqualTo(Instant.parse("2024-01-15T10:30:00Z"));
  }

  @Test
  void parse_withMilliseconds_parsesCorrectly() {
    String content = "2024-01-15T10:30:00.123Z ERROR with millis";
    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).hasSize(1);
    assertThat(entries.get(0).level()).isEqualTo("ERROR");
  }

  @Test
  void parse_warnLevel_parsesCorrectly() {
    String content = "2024-01-15T10:30:00Z WARN low disk space";
    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).hasSize(1);
    assertThat(entries.get(0).level()).isEqualTo("WARN");
  }

  @Test
  void parse_warningLevel_parsesCorrectly() {
    String content = "2024-01-15T10:30:00Z WARNING deprecated API usage";
    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).hasSize(1);
    assertThat(entries.get(0).level()).isIn("WARN", "WARNING");
  }

  @Test
  void parse_debugLevel_parsesCorrectly() {
    String content = "2024-01-15T10:30:00Z DEBUG entering method";
    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).hasSize(1);
    assertThat(entries.get(0).level()).isEqualTo("DEBUG");
  }

  @Test
  void parse_fatalLevel_parsesCorrectly() {
    String content = "2024-01-15T10:30:00Z FATAL system crash";
    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).hasSize(1);
    assertThat(entries.get(0).level()).isEqualTo("FATAL");
  }

  @Test
  void parse_criticalLevel_parsesCorrectly() {
    String content = "2024-01-15T10:30:00Z CRITICAL out of memory";
    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).hasSize(1);
    assertThat(entries.get(0).level()).isEqualTo("CRITICAL");
  }

  @Test
  void parse_bracketedLevel_parsesCorrectly() {
    String content = "2024-01-15T10:30:00Z [ERROR] something broke";
    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).hasSize(1);
    assertThat(entries.get(0).level()).isEqualTo("ERROR");
  }

  @Test
  void parse_noMatchingPattern_returnsInfoLevel() {
    String content = "just some random text without a timestamp";
    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).hasSize(1);
    assertThat(entries.get(0).level()).isEqualTo("INFO");
    assertThat(entries.get(0).message()).isEqualTo("just some random text without a timestamp");
  }

  @Test
  void parse_blankLines_skipped() {
    String content =
        """
                2024-01-15T10:30:00Z ERROR first

                2024-01-15T10:30:01Z INFO second
                """;

    List<LogEntry> entries = parser.parse(content);
    assertThat(entries).hasSize(2);
  }

  @Test
  void parse_multipleEntries_parsesAll() {
    String content =
        """
                2024-01-15T10:30:00Z ERROR first error
                2024-01-15T10:30:01Z WARN a warning
                2024-01-15T10:30:02Z INFO informational
                """;

    List<LogEntry> entries = parser.parse(content);
    assertThat(entries).hasSize(3);
    assertThat(entries.get(0).level()).isEqualTo("ERROR");
    assertThat(entries.get(1).level()).isEqualTo("WARN");
    assertThat(entries.get(2).level()).isEqualTo("INFO");
  }

  @Test
  void parse_spaceTimeSeparator_parsesCorrectly() {
    String content = "2024-01-15 10:30:00Z INFO space separated";
    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).hasSize(1);
    assertThat(entries.get(0).level()).isEqualTo("INFO");
  }

  @Test
  void parse_invalidTimestamp_usesCurrentTime() {
    // This matches the regex but the timestamp can't be parsed as Instant
    String content = "2024-13-45T99:99:99Z ERROR bad time";
    Instant before = Instant.now();
    List<LogEntry> entries = parser.parse(content);

    assertThat(entries.get(0).timestamp()).isAfterOrEqualTo(before);
  }

  @Test
  void parse_sourceIsAlwaysEmpty() {
    String content = "2024-01-15T10:30:00Z ERROR test";
    List<LogEntry> entries = parser.parse(content);
    assertThat(entries.get(0).source()).isEmpty();
  }

  @Test
  void parse_metadataIsAlwaysEmpty() {
    String content = "2024-01-15T10:30:00Z ERROR test";
    List<LogEntry> entries = parser.parse(content);
    assertThat(entries.get(0).metadata()).isEmpty();
  }

  @Test
  void parse_caseInsensitiveLevel() {
    String content = "2024-01-15T10:30:00Z error lowercase level";
    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).hasSize(1);
    assertThat(entries.get(0).level()).isEqualTo("ERROR");
  }

  @Test
  void parse_javaStackTrace_staysWithTheLineThatLoggedIt() {
    String content =
        """
        2026-11-05T08:41:17Z INFO  [exec-3] c.a.LoginController - Login attempt
        2026-11-05T08:41:17Z ERROR [exec-3] c.a.LoginController - Unhandled exception
        java.lang.NullPointerException: getPasswordHash() is null
            at com.acme.auth.PasswordPolicy.isExpired(PasswordPolicy.java:31)
            at com.acme.auth.LoginService.login(LoginService.java:57)
        Caused by: java.lang.IllegalStateException: no hash
        \tat com.acme.auth.User.hash(User.java:9)
        \t... 12 more
        2026-11-05T08:41:20Z INFO  [exec-5] c.a.LoginController - Login ok
        """;

    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).extracting(LogEntry::level).containsExactly("INFO", "ERROR", "INFO");
    LogEntry error = entries.get(1);
    assertThat(error.timestamp()).isEqualTo(Instant.parse("2026-11-05T08:41:17Z"));
    assertThat(error.message())
        .startsWith("[exec-3] c.a.LoginController - Unhandled exception\n")
        .contains("java.lang.NullPointerException: getPasswordHash() is null")
        .contains("    at com.acme.auth.LoginService.login(LoginService.java:57)")
        .contains("Caused by: java.lang.IllegalStateException: no hash")
        .endsWith("\t... 12 more");
  }

  @Test
  void parse_pythonTraceback_staysWithItsErrorIncludingChainedOnes() {
    String content =
        """
        2024-01-15 10:30:00,123 - app.db - ERROR - query failed
        Traceback (most recent call last):
          File "app/db.py", line 12, in run
            cur.execute(q)
        psycopg2.OperationalError: too many clients

        During handling of the above exception, another exception occurred:

        Traceback (most recent call last):
          File "app/main.py", line 3, in <module>
        RuntimeError: db down
        """;

    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).hasSize(1);
    assertThat(entries.get(0).level()).isEqualTo("ERROR");
    assertThat(entries.get(0).timestamp()).isEqualTo(Instant.parse("2024-01-15T10:30:00.123Z"));
    assertThat(entries.get(0).message())
        .startsWith("query failed\n")
        .contains("  File \"app/db.py\", line 12, in run")
        .endsWith("RuntimeError: db down");
  }

  @Test
  void parse_traceWithNoLogLine_isAnErrorEntry() {
    String content =
        """
        Exception in thread "main" java.lang.IllegalStateException: nope
        \tat com.acme.Main.run(Main.java:1)
        \tat com.acme.Main.main(Main.java:9)
        """;

    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).hasSize(1);
    assertThat(entries.get(0).level()).isEqualTo("ERROR");
    assertThat(entries.get(0).message()).contains("Main.java:9");
  }

  @Test
  void parse_exceptionAfterAnInfoLine_startsItsOwnErrorEntry() {
    String content =
        """
        2024-01-15T10:30:00Z INFO started
        java.lang.RuntimeException: later
        \tat com.acme.Job.run(Job.java:1)
        """;

    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).extracting(LogEntry::level).containsExactly("INFO", "ERROR");
    assertThat(entries.get(1).timestamp()).isEqualTo(Instant.parse("2024-01-15T10:30:00Z"));
    assertThat(entries.get(1).message()).endsWith("Job.java:1)");
  }

  @Test
  void parse_lineWithoutTimestamp_takesThePreviousTimestamp() {
    String content =
        """
        2024-01-15T10:30:00Z ERROR first
        some note without a timestamp
        """;

    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).hasSize(2);
    assertThat(entries.get(1).level()).isEqualTo("INFO");
    assertThat(entries.get(1).timestamp()).isEqualTo(Instant.parse("2024-01-15T10:30:00Z"));
  }

  @Test
  void parse_commonTimestampAndLevelLayouts() {
    String content =
        """
        2024-01-15 10:30:00,123 [main] ERROR com.foo.Bar - boom
        2024-01-15T10:30:00.123+05:30  ERROR 12345 --- [exec-1] c.e.UserService : NPE
        2024-01-15 10:30:00 -0500 WARN slow
        [2024-01-15 10:30:00] production.CRITICAL: Laravel thing
        2024-01-15 10:30:00 SEVERE java.util.logging message
        2024-01-15T10:30:00.1234567Z output with no level
        """;

    List<LogEntry> entries = parser.parse(content);

    assertThat(entries)
        .extracting(LogEntry::level)
        .containsExactly("ERROR", "ERROR", "WARN", "CRITICAL", "ERROR", "INFO");
    assertThat(entries)
        .extracting(LogEntry::timestamp)
        .containsExactly(
            Instant.parse("2024-01-15T10:30:00.123Z"),
            Instant.parse("2024-01-15T05:00:00.123Z"),
            Instant.parse("2024-01-15T15:30:00Z"),
            Instant.parse("2024-01-15T10:30:00Z"),
            Instant.parse("2024-01-15T10:30:00Z"),
            Instant.parse("2024-01-15T10:30:00.1234567Z"));
    assertThat(entries.get(0).message()).isEqualTo("com.foo.Bar - boom");
    assertThat(entries.get(3).message()).isEqualTo("Laravel thing");
    assertThat(entries.get(5).message()).isEqualTo("output with no level");
  }

  @Test
  void parse_timestampOnEveryLine_stillKeepsTheTraceTogether() {
    String content =
        """
        2024-01-15T10:30:00.1000000Z ERROR Tests failed
        2024-01-15T10:30:00.2000000Z java.lang.AssertionError: expected 1
        2024-01-15T10:30:00.3000000Z \tat com.acme.FooTest.t(FooTest.java:22)
        2024-01-15T10:30:01.0000000Z [INFO] next step
        """;

    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).extracting(LogEntry::level).containsExactly("ERROR", "INFO");
    assertThat(entries.get(0).message())
        .isEqualTo(
            "Tests failed\njava.lang.AssertionError: expected 1\n"
                + "\tat com.acme.FooTest.t(FooTest.java:22)");
  }

  @Test
  void parse_levelAtLineStartWithoutTimestamp() {
    String content =
        """
        [INFO] Building shop
        [ERROR] Failed to execute goal compile
        ERROR: relation "users" does not exist
        errors happen
          [WARNING] indented, still its own entry
        """;

    List<LogEntry> entries = parser.parse(content);

    assertThat(entries)
        .extracting(LogEntry::level)
        .containsExactly("INFO", "ERROR", "ERROR", "INFO", "WARNING");
    assertThat(entries.get(1).message()).isEqualTo("Failed to execute goal compile");
    assertThat(entries.get(2).message()).isEqualTo("relation \"users\" does not exist");
  }

  @Test
  void parse_veryLongTrace_keepsALimitedNumberOfLines() {
    StringBuilder content = new StringBuilder("2024-01-15T10:30:00Z ERROR deep\n");
    for (int i = 0; i < PlainTextLogParser.MAX_FOLDED_LINES + 5; i++) {
      content.append("\tat com.acme.Deep.m(Deep.java:").append(i).append(")\n");
    }

    List<LogEntry> entries = parser.parse(content.toString());

    assertThat(entries).hasSize(1);
    assertThat(entries.get(0).message().lines()).hasSize(PlainTextLogParser.MAX_FOLDED_LINES + 2);
    assertThat(entries.get(0).message()).endsWith("... (5 more lines not kept)");
  }

  @Test
  void parse_kubernetesNodeLogs_dropTheStreamAndKeepTheTrace() {
    String content =
        """
                2026-12-22T10:30:00.123456789Z stdout F 2026-12-22 10:30:00,100 INFO [main] c.a.App - up
                2026-12-22T10:30:05.000000001Z stderr F 2026-12-22 10:30:05,000 ERROR [http-1] c.a.Pay - failed
                2026-12-22T10:30:05.000000002Z stderr F java.lang.IllegalStateException: gateway down
                2026-12-22T10:30:05.000000003Z stderr F \tat com.acme.Pay.charge(Pay.java:42)
                2026-12-22T10:30:06Z stdout F
                2026-12-22T10:30:07Z stdout F no level here
                """;

    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).extracting(LogEntry::level).containsExactly("INFO", "ERROR", "INFO");
    assertThat(entries.get(1).timestamp()).isEqualTo(Instant.parse("2026-12-22T10:30:05Z"));
    assertThat(entries.get(1).message())
        .isEqualTo(
            "[http-1] c.a.Pay - failed\n"
                + "java.lang.IllegalStateException: gateway down\n"
                + "\tat com.acme.Pay.charge(Pay.java:42)");
    assertThat(entries.get(2).timestamp()).isEqualTo(Instant.parse("2026-12-22T10:30:07Z"));
    assertThat(entries.get(2).message()).isEqualTo("no level here");
  }
}
