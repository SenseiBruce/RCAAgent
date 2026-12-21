package com.rca.agent.analyzer.log;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rca.agent.config.RcaProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LogAnalyzerServiceTest {

  private LogAnalyzerService service;
  private RcaProperties properties;

  @TempDir Path tempDir;

  @BeforeEach
  void setUp() {
    properties = new RcaProperties();
    properties.getLog().setMaxFileSizeMb(1);
    List<LogParser> parsers = List.of(new JsonLogParser(), new PlainTextLogParser());
    service = new LogAnalyzerService(parsers, properties);
  }

  @Test
  void analyze_plainText_parsesEntries() {
    String content =
        """
                2024-01-15T10:30:00Z ERROR first error
                2024-01-15T10:30:01Z INFO info msg
                """;

    List<LogEntry> entries = service.analyze(content);

    assertThat(entries).hasSize(2);
  }

  @Test
  void analyze_jsonContent_usesJsonParser() {
    String content =
        "{\"level\": \"ERROR\", \"message\": \"json error\", \"timestamp\": \"2024-01-15T10:30:00Z\"}";

    List<LogEntry> entries = service.analyze(content);

    assertThat(entries).hasSize(1);
    assertThat(entries.get(0).message()).isEqualTo("json error");
  }

  @Test
  void analyzeFromFile_validFile_parsesContent() throws IOException {
    Path logFile = tempDir.resolve("test.log");
    Files.writeString(logFile, "2024-01-15T10:30:00Z ERROR file error\n");

    List<LogEntry> entries = service.analyzeFromFile(logFile.toString());

    assertThat(entries).hasSize(1);
    assertThat(entries.get(0).message()).contains("file error");
  }

  @Test
  void analyzeFromFile_exceedsMaxSize_throwsException() throws IOException {
    Path logFile = tempDir.resolve("large.log");
    // Create file > 1MB (our test limit)
    byte[] data = new byte[2 * 1024 * 1024];
    Files.write(logFile, data);

    assertThatThrownBy(() -> service.analyzeFromFile(logFile.toString()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("exceeds max size");
  }

  @Test
  void filterErrors_returnsOnlyErrors() {
    String content =
        """
                2024-01-15T10:30:00Z ERROR an error
                2024-01-15T10:30:01Z INFO info msg
                2024-01-15T10:30:02Z WARN a warning
                2024-01-15T10:30:03Z FATAL fatal issue
                2024-01-15T10:30:04Z CRITICAL critical issue
                2024-01-15T10:30:05Z DEBUG debug msg
                """;

    List<LogEntry> entries = service.analyze(content);
    List<LogEntry> errors = service.filterErrors(entries);

    assertThat(errors).hasSize(4);
    assertThat(errors.stream().map(LogEntry::level))
        .containsExactlyInAnyOrder("ERROR", "WARN", "FATAL", "CRITICAL");
  }

  @Test
  void summarizeForLlm_withErrors_includesErrorEntries() {
    String content =
        """
                2024-01-15T10:30:00Z ERROR database timeout
                2024-01-15T10:30:01Z INFO request started
                """;

    List<LogEntry> entries = service.analyze(content);
    String summary = service.summarizeForLlm(entries);

    assertThat(summary).contains("LOG ANALYSIS:");
    assertThat(summary).contains("Total entries: 2");
    assertThat(summary).contains("Errors/Warnings: 1");
    assertThat(summary).contains("database timeout");
  }

  @Test
  void summarizeForLlm_noErrors_includesAllEntries() {
    // Use LogEntry directly to avoid parser ambiguity
    List<LogEntry> entries =
        List.of(
            new LogEntry(
                Instant.parse("2024-01-15T10:30:00Z"),
                "INFO",
                "first info",
                "",
                java.util.Map.of()),
            new LogEntry(
                Instant.parse("2024-01-15T10:30:01Z"),
                "INFO",
                "second info",
                "",
                java.util.Map.of()));
    String summary = service.summarizeForLlm(entries);

    assertThat(summary).contains("Errors/Warnings: 0");
    assertThat(summary).contains("first info");
    assertThat(summary).contains("second info");
  }

  @Test
  void analyze_fallsBackToPlainText_whenNoJsonParser() {
    // When content isn't JSON, it should fall back to PlainTextLogParser
    String content = "just plain text";
    List<LogEntry> entries = service.analyze(content);
    assertThat(entries).hasSize(1);
  }

  @Test
  void summarizeForLlm_keepsTheStackTraceOfAnError() {
    String content =
        """
        2024-01-15T10:30:00Z INFO request started
        2024-01-15T10:30:01Z ERROR login failed
        java.lang.NullPointerException: getPasswordHash() is null
            at com.acme.auth.PasswordPolicy.isExpired(PasswordPolicy.java:31)
        """;

    String summary = service.summarizeForLlm(service.analyze(content));

    assertThat(summary).contains("Total entries: 2");
    assertThat(summary).contains("Errors/Warnings: 1");
    assertThat(summary)
        .contains(
            "ERROR - login failed\n"
                + "java.lang.NullPointerException: getPasswordHash() is null\n"
                + "    at com.acme.auth.PasswordPolicy.isExpired(PasswordPolicy.java:31)");
  }

  @Test
  void condenseTrace_shortensLongRunsOfFramesButKeepsEveryCause() {
    StringBuilder message = new StringBuilder("deep\njava.lang.RuntimeException: top");
    for (int i = 0; i < 30; i++) {
      message.append("\n\tat com.acme.F.m").append(i).append("(F.java:").append(i).append(")");
    }
    message.append("\nCaused by: java.lang.IllegalArgumentException: root");
    for (int i = 0; i < 3; i++) {
      message.append("\n\tat com.acme.G.n").append(i).append("(G.java:").append(i).append(")");
    }

    String condensed = LogAnalyzerService.condenseTrace(message.toString());

    int head = LogAnalyzerService.TRACE_HEAD;
    int tail = LogAnalyzerService.TRACE_TAIL;
    assertThat(condensed.lines()).hasSize(2 + head + 1 + tail + 1 + 3);
    assertThat(condensed)
        .startsWith("deep\njava.lang.RuntimeException: top\n\tat com.acme.F.m0(F.java:0)")
        .contains("... (" + (30 - head - tail) + " frames left out)")
        .contains("(F.java:" + (head - 1) + ")")
        .doesNotContain("(F.java:" + head + ")")
        .contains("(F.java:29)")
        .contains("Caused by: java.lang.IllegalArgumentException: root")
        .endsWith("\tat com.acme.G.n2(G.java:2)");
  }

  @Test
  void condenseTrace_leavesShortMessagesAlone() {
    String message = "boom\n\tat com.acme.A.b(A.java:1)";
    assertThat(LogAnalyzerService.condenseTrace(message)).isEqualTo(message);
  }

  @Test
  void summarizeForLlm_masksSecretsInMessages() {
    String content =
        """
                2024-01-15T10:30:00Z ERROR login to postgres://app:Sup3rS3cret@db:5432/orders failed
                2024-01-15T10:30:01Z ERROR upstream refused key AKIAIOSFODNN7EXAMPLE
                """;

    String summary = service.summarizeForLlm(service.analyze(content));

    assertThat(summary)
        .contains("postgres://[REDACTED:url-credentials]@db:5432/orders failed")
        .contains("refused key [REDACTED:aws-key]")
        .doesNotContain("Sup3rS3cret")
        .doesNotContain("AKIAIOSFODNN7EXAMPLE");
  }

  @Test
  void summarizeForLlm_redactionOff_keepsMessages() {
    properties.getLog().setRedactSecrets(false);
    String content = "2024-01-15T10:30:00Z ERROR refused key AKIAIOSFODNN7EXAMPLE\n";

    assertThat(service.summarizeForLlm(service.analyze(content))).contains("AKIAIOSFODNN7EXAMPLE");
  }

  @Test
  void redactForLlm_masksUnlessTurnedOff() {
    assertThat(service.redactForLlm("checkout fails with password=hunter2"))
        .isEqualTo("checkout fails with password=[REDACTED:secret]");
    assertThat(service.redactForLlm(null)).isNull();

    properties.getLog().setRedactSecrets(false);
    assertThat(service.redactForLlm("password=hunter2")).isEqualTo("password=hunter2");
  }
}
