package com.rca.agent.alert;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rca.agent.analyzer.git.TimeWindowParser;
import com.rca.agent.analyzer.log.PlainTextLogParser;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class GenericAlertParserTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  static final String FULL =
      """
      {
        "id": "dd-123",
        "title": "Checkout p99 latency above 2s",
        "description": "p99 is 3.4s on checkout-api",
        "severity": "critical",
        "service": "checkout-api",
        "startedAt": "2026-12-13T10:00:00+05:30",
        "url": "https://app.datadoghq.com/monitors/123",
        "repo": "https://github.com/acme/checkout.git",
        "branch": "release",
        "logs": [
          "2026-12-13T04:29:58Z WARN slow query 1800ms",
          "2026-12-13T04:30:00Z ERROR HikariPool-1 - Connection is not available"
        ]
      }
      """;

  private static JsonNode json(String s) throws Exception {
    return MAPPER.readTree(s);
  }

  @Test
  void fullAlert_usesItsOwnLogsRepoAndBranch() throws Exception {
    AlertEvent event =
        GenericAlertParser.parse(json(FULL), "https://github.com/acme/default.git", "main")
            .orElseThrow();

    assertThat(event.source()).isEqualTo("generic");
    assertThat(event.issueDescription())
        .isEqualTo(
            "Alert 'Checkout p99 latency above 2s' (service checkout-api, severity critical):"
                + " p99 is 3.4s on checkout-api");
    assertThat(event.logContent())
        .isEqualTo(
            "2026-12-13T04:29:58Z WARN slow query 1800ms\n"
                + "2026-12-13T04:30:00Z ERROR HikariPool-1 - Connection is not available");
    assertThat(event.repo()).isEqualTo("https://github.com/acme/checkout.git");
    assertThat(event.branch()).isEqualTo("release");
    assertThat(event.link()).isEqualTo("https://app.datadoghq.com/monitors/123");
    assertThat(event.fingerprint()).isEqualTo("generic|dd-123");

    var range = TimeWindowParser.parse(event.timeWindow());
    assertThat(range.start()).isEqualTo(Instant.parse("2026-12-12T04:30:00Z"));
    assertThat(range.end()).isEqualTo(Instant.parse("2026-12-13T05:30:00Z"));
  }

  @Test
  void titleOnly_getsALogLineAndTheDefaults() throws Exception {
    JsonNode payload = json("{\"title\":\"Disk 95% full\"}");
    AlertEvent event = GenericAlertParser.parse(payload, "/srv/repo", "main").orElseThrow();

    assertThat(event.issueDescription()).isEqualTo("Alert 'Disk 95% full'");
    assertThat(event.logContent()).endsWith(" ERROR [Disk 95% full]");
    assertThat(new PlainTextLogParser().parse(event.logContent()).get(0).level())
        .isEqualTo("ERROR");
    assertThat(event.repo()).isEqualTo("/srv/repo");
    assertThat(event.branch()).isEqualTo("main");
    assertThat(event.timeWindow()).isNull();
    assertThat(event.link()).isNull();
    assertThat(event.fingerprint()).isNull();
  }

  @Test
  void repoWithoutBranch_usesThatRepositorysDefaultBranch() throws Exception {
    String body =
        "{\"title\":\"t\",\"repo\":\"https://github.com/acme/other\",\"severity\":\"low\"}";
    AlertEvent event = GenericAlertParser.parse(json(body), "/srv/repo", "main").orElseThrow();

    assertThat(event.repo()).isEqualTo("https://github.com/acme/other");
    assertThat(event.branch()).isNull();
    assertThat(event.logContent()).contains(" WARN [t]");
  }

  @Test
  void logsAsOneString_areSplitIntoLinesAndCapped() throws Exception {
    StringBuilder logs = new StringBuilder();
    for (int i = 0; i < GenericAlertParser.MAX_LOG_LINES + 3; i++) {
      logs.append("2026-12-13T10:00:00Z ERROR line ").append(i).append("\\n");
    }
    String body = "{\"title\":\"t\",\"logs\":\"" + logs + "\"}";
    AlertEvent event = GenericAlertParser.parse(json(body), null, null).orElseThrow();

    String[] lines = event.logContent().split("\n");
    assertThat(lines).hasSize(GenericAlertParser.MAX_LOG_LINES + 1);
    assertThat(lines[0]).isEqualTo("2026-12-13T10:00:00Z ERROR line 0");
    assertThat(lines[lines.length - 1]).endsWith(" WARN 3 more log lines not shown");
  }

  @Test
  void logArray_keepsTextLinesOnly() throws Exception {
    String body = "{\"title\":\"t\",\"logs\":[\"a\\nb\", 5, {\"x\":1}, \"  \", null, \"c\"]}";
    AlertEvent event = GenericAlertParser.parse(json(body), null, null).orElseThrow();

    assertThat(event.logContent()).isEqualTo("a\nb\n5\nc");
  }

  @Test
  void missingTitle_orTitleThatIsNotText_isRejected() throws Exception {
    assertThat(GenericAlertParser.parse(json("{}"), null, null)).isEmpty();
    assertThat(GenericAlertParser.parse(json("{\"title\":\"  \"}"), null, null)).isEmpty();
    assertThat(GenericAlertParser.parse(json("{\"title\":{\"a\":1}}"), null, null)).isEmpty();
  }

  @Test
  void fieldsWithLineBreaks_cannotAddLogLines() throws Exception {
    String body =
        """
        {"title":"a\\n2026-12-13T00:00:00Z ERROR forged","service":"s\\r\\nx",
         "url":"javascript:alert(1)","startedAt":"yesterday"}
        """;
    AlertEvent event = GenericAlertParser.parse(json(body), null, null).orElseThrow();

    assertThat(event.logContent()).doesNotContain("\n");
    assertThat(event.logContent()).endsWith("[a 2026-12-13T00:00:00Z ERROR forged] service=s x");
    assertThat(event.link()).isNull();
    assertThat(event.timeWindow()).isNull();
  }
}
