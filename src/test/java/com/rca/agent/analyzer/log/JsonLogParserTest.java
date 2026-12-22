package com.rca.agent.analyzer.log;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JsonLogParserTest {

  private JsonLogParser parser;

  @BeforeEach
  void setUp() {
    parser = new JsonLogParser();
  }

  @Test
  void canParse_jsonObject_returnsTrue() {
    assertThat(parser.canParse("{\"level\": \"ERROR\"}")).isTrue();
  }

  @Test
  void canParse_jsonArray_returnsTrue() {
    assertThat(parser.canParse("[{\"level\": \"ERROR\"}]")).isTrue();
  }

  @Test
  void canParse_plainText_returnsFalse() {
    assertThat(parser.canParse("2024-01-01 ERROR something broke")).isFalse();
  }

  @Test
  void canParse_withWhitespace_returnsTrue() {
    assertThat(parser.canParse("  {\"level\": \"ERROR\"}")).isTrue();
  }

  @Test
  void parse_validJsonLines_parsesCorrectly() {
    String content =
        """
                {"timestamp": "2024-01-15T10:30:00Z", "level": "ERROR", "message": "NPE occurred", "logger": "UserService"}
                {"timestamp": "2024-01-15T10:30:01Z", "level": "INFO", "message": "Request received", "source": "Controller"}
                """;

    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).hasSize(2);
    assertThat(entries.get(0).level()).isEqualTo("ERROR");
    assertThat(entries.get(0).message()).isEqualTo("NPE occurred");
    assertThat(entries.get(0).source()).isEqualTo("UserService");
    assertThat(entries.get(0).timestamp()).isEqualTo(Instant.parse("2024-01-15T10:30:00Z"));
    assertThat(entries.get(1).source()).isEqualTo("Controller");
  }

  @Test
  void parse_alternateFieldNames_parsesCorrectly() {
    String content =
        """
                {"@timestamp": "2024-01-15T10:30:00Z", "severity": "WARN", "msg": "Slow query", "class": "DBPool"}
                """;

    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).hasSize(1);
    assertThat(entries.get(0).level()).isEqualTo("WARN");
    assertThat(entries.get(0).message()).isEqualTo("Slow query");
    assertThat(entries.get(0).source()).isEqualTo("DBPool");
  }

  @Test
  void parse_timeField_parsesCorrectly() {
    String content =
        "{\"time\": \"2024-03-01T08:00:00Z\", \"level\": \"DEBUG\", \"message\": \"test\"}";
    List<LogEntry> entries = parser.parse(content);
    assertThat(entries.get(0).timestamp()).isEqualTo(Instant.parse("2024-03-01T08:00:00Z"));
  }

  @Test
  void parse_datetimeField_parsesCorrectly() {
    String content =
        "{\"datetime\": \"2024-03-01T08:00:00Z\", \"level\": \"INFO\", \"message\": \"test\"}";
    List<LogEntry> entries = parser.parse(content);
    assertThat(entries.get(0).timestamp()).isEqualTo(Instant.parse("2024-03-01T08:00:00Z"));
  }

  @Test
  void parse_noTimestamp_usesCurrentTime() {
    String content = "{\"level\": \"ERROR\", \"message\": \"no time\"}";
    Instant before = Instant.now();
    List<LogEntry> entries = parser.parse(content);
    assertThat(entries.get(0).timestamp()).isAfterOrEqualTo(before);
  }

  @Test
  void parse_invalidTimestamp_usesCurrentTime() {
    String content =
        "{\"timestamp\": \"not-a-date\", \"level\": \"ERROR\", \"message\": \"bad time\"}";
    Instant before = Instant.now();
    List<LogEntry> entries = parser.parse(content);
    assertThat(entries.get(0).timestamp()).isAfterOrEqualTo(before);
  }

  @Test
  void parse_missingFields_returnsEmptyStrings() {
    String content = "{\"foo\": \"bar\"}";
    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).hasSize(1);
    assertThat(entries.get(0).level()).isEmpty();
    assertThat(entries.get(0).message()).isEmpty();
    assertThat(entries.get(0).source()).isEmpty();
  }

  @Test
  void parse_emptyLines_skipped() {
    String content =
        """
                {"level": "ERROR", "message": "first"}

                {"level": "INFO", "message": "second"}
                """;

    List<LogEntry> entries = parser.parse(content);
    assertThat(entries).hasSize(2);
  }

  @Test
  void parse_invalidJson_skipped() {
    String content =
        """
                {"level": "ERROR", "message": "valid"}
                {invalid json here
                {"level": "INFO", "message": "also valid"}
                """;

    List<LogEntry> entries = parser.parse(content);
    assertThat(entries).hasSize(2);
  }

  @Test
  void parse_nonJsonStartingLine_skipped() {
    String content =
        """
                some plain text line
                {"level": "ERROR", "message": "valid"}
                """;

    List<LogEntry> entries = parser.parse(content);
    assertThat(entries).hasSize(1);
  }

  @Test
  void parse_metadata_extracted() {
    String content =
        "{\"level\": \"ERROR\", \"message\": \"test\", \"traceId\": \"abc123\", \"spanId\": \"def456\"}";
    List<LogEntry> entries = parser.parse(content);

    assertThat(entries.get(0).metadata()).containsEntry("traceId", "abc123");
    assertThat(entries.get(0).metadata()).containsEntry("spanId", "def456");
  }

  @Test
  void parse_errorField_usedAsMessage() {
    String content = "{\"level\": \"ERROR\", \"error\": \"something failed\"}";
    List<LogEntry> entries = parser.parse(content);
    assertThat(entries.get(0).message()).isEqualTo("something failed");
  }

  @Test
  void parse_logLevelField_usedAsLevel() {
    String content = "{\"log_level\": \"CRITICAL\", \"message\": \"test\"}";
    List<LogEntry> entries = parser.parse(content);
    assertThat(entries.get(0).level()).isEqualTo("CRITICAL");
  }

  @Test
  void parse_stackTraceField_isAddedToTheMessage() {
    String content =
        """
        {"level":"ERROR","message":"login failed","stack_trace":"java.lang.NullPointerException\\n\\tat a.B.c(B.java:4)"}
        {"level":"ERROR","msg":"boom","err":{"type":"TypeError","stack":"TypeError: x\\n    at f (app.js:3:1)"}}
        {"level":"ERROR","message":"same","error":{"stack_trace":"same"}}
        {"level":"INFO","message":"no trace"}
        """;

    List<LogEntry> entries = parser.parse(content);

    assertThat(entries)
        .extracting(LogEntry::message)
        .containsExactly(
            "login failed\njava.lang.NullPointerException\n\tat a.B.c(B.java:4)",
            "boom\nTypeError: x\n    at f (app.js:3:1)",
            "same",
            "no trace");
  }

  @Test
  void parse_dockerJsonFile_readsTheLoggedLineAndFoldsItsTrace() {
    String content =
        """
        {"log":"2026-12-22 10:30:00,100 INFO  [main] c.a.App - started\\n","stream":"stdout","time":"2026-12-22T10:30:00.1Z"}
        {"log":"2026-12-22 10:30:05,200 ERROR [http-1] c.a.Checkout - payment failed\\n","stream":"stderr","time":"2026-12-22T10:30:05.2Z"}
        {"log":"java.lang.IllegalStateException: gateway down\\n","stream":"stderr","time":"2026-12-22T10:30:05.2Z"}
        {"log":"\\tat com.acme.Checkout.pay(Checkout.java:42)\\n","stream":"stderr","time":"2026-12-22T10:30:05.2Z"}
        {"log":"plain line\\n","stream":"stdout","time":"2026-12-22T10:30:06Z"}
        """;

    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).extracting(LogEntry::level).containsExactly("INFO", "ERROR", "INFO");
    assertThat(entries.get(1).timestamp()).isEqualTo(Instant.parse("2026-12-22T10:30:05.2Z"));
    assertThat(entries.get(1).message())
        .isEqualTo(
            "[http-1] c.a.Checkout - payment failed\n"
                + "java.lang.IllegalStateException: gateway down\n"
                + "\tat com.acme.Checkout.pay(Checkout.java:42)");
    assertThat(entries.get(2).message()).isEqualTo("plain line");
  }

  @Test
  void parse_pinoNumericLevelsAndEpochMillis() {
    String content =
        """
        {"level":30,"time":1766399400000,"msg":"listening"}
        {"level":50,"time":1766399401500,"msg":"db down","err":{"stack":"Error: db down\\n    at q (db.js:9:3)"}}
        {"level":60,"time":1766399402000,"msg":"exiting"}
        """;

    List<LogEntry> entries = parser.parse(content);

    assertThat(entries).extracting(LogEntry::level).containsExactly("INFO", "ERROR", "FATAL");
    assertThat(entries.get(1).timestamp()).isEqualTo(Instant.parse("2025-12-22T10:30:01.500Z"));
    assertThat(entries.get(1).message()).isEqualTo("db down\nError: db down\n    at q (db.js:9:3)");
  }

  @Test
  void parse_zapSecondsCallerAndStacktrace() {
    String content =
        """
        {"level":"dpanic","ts":1766399400.25,"caller":"api/server.go:88","msg":"nil handler","stacktrace":"main.run\\n\\t/app/main.go:12"}
        """;

    LogEntry entry = parser.parse(content).getFirst();

    assertThat(entry.level()).isEqualTo("FATAL");
    assertThat(entry.timestamp()).isEqualTo(Instant.parse("2025-12-22T10:30:00.250Z"));
    assertThat(entry.source()).isEqualTo("api/server.go:88");
    assertThat(entry.message()).isEqualTo("nil handler\nmain.run\n\t/app/main.go:12");
  }

  @Test
  void parse_journaldJson() {
    String content =
        """
        {"__REALTIME_TIMESTAMP":"1766399400123456","PRIORITY":"3","SYSLOG_IDENTIFIER":"checkout","MESSAGE":"payment failed"}
        """;

    LogEntry entry = parser.parse(content).getFirst();

    assertThat(entry.level()).isEqualTo("ERROR");
    assertThat(entry.timestamp()).isEqualTo(Instant.parse("2025-12-22T10:30:00.123456Z"));
    assertThat(entry.source()).isEqualTo("checkout");
    assertThat(entry.message()).isEqualTo("payment failed");
  }

  @Test
  void parse_otherCommonLayouts() {
    String content =
        """
        {"@timestamp":"2026-12-22T10:30:00Z","log.level":"error","message":"ecs","log.logger":"a.B"}
        {"timestamp":"2026-12-22T10:30:00Z","severity":"ERROR","textPayload":"gcp text"}
        {"timestamp":"2026-12-22T10:30:00Z","level":"err","event":"structlog event"}
        {"logger_name":"c.a.Svc","level":"WARN","message":"logstash encoder"}
        """;

    List<LogEntry> entries = parser.parse(content);

    assertThat(entries)
        .extracting(LogEntry::message)
        .containsExactly("ecs", "gcp text", "structlog event", "logstash encoder");
    assertThat(entries)
        .extracting(LogEntry::level)
        .containsExactly("error", "ERROR", "ERROR", "WARN");
    assertThat(entries).extracting(LogEntry::source).containsExactly("a.B", "", "", "c.a.Svc");
  }
}
