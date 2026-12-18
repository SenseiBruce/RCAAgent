package com.rca.agent.alert;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rca.agent.analyzer.git.TimeWindowParser;
import com.rca.agent.analyzer.log.PlainTextLogParser;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class OpsgenieParserTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  static final String CREATED =
      """
      {
        "action": "Create",
        "alert": {
          "alertId": "70413a06-38d6-4c85-92b8-5ebc900d42e2",
          "message": "Checkout error rate above 5%",
          "tags": ["prod", "db", ""],
          "tinyId": "1791",
          "entity": "checkout-api",
          "alias": "checkout-errors",
          "createdAt": 1797156000000,
          "username": "Alert API",
          "description": "HikariPool-1 - Connection is not available\\n\\n  at Orders.java:42",
          "priority": "P1",
          "source": "Datadog"
        },
        "source": {"name": "", "type": "API"},
        "integrationName": "Webhook",
        "integrationType": "Webhook"
      }
      """;

  private static final String DESCRIPTION =
      "HikariPool-1 - Connection is not available\\n\\n  at Orders.java:42";

  private static JsonNode json(String s) throws Exception {
    return MAPPER.readTree(s);
  }

  private static String withDescription(String description) {
    return CREATED.replace(DESCRIPTION, description);
  }

  @Test
  void createdAlert_becomesOneAlert() throws Exception {
    AlertEvent event =
        OpsgenieParser.parse(json(CREATED), "https://github.com/acme/shop.git", "main")
            .orElseThrow();

    assertThat(event.source()).isEqualTo("opsgenie");
    assertThat(event.issueDescription())
        .isEqualTo("Opsgenie alert on checkout-api (priority P1): Checkout error rate above 5%");
    assertThat(event.logContent())
        .isEqualTo(
            "2026-12-13T10:00:00Z ERROR [Opsgenie #1791 P1] entity=checkout-api source=Datadog"
                + " tags=prod,db: Checkout error rate above 5%\n"
                + "HikariPool-1 - Connection is not available\n"
                + "at Orders.java:42");
    assertThat(event.repo()).isEqualTo("https://github.com/acme/shop.git");
    assertThat(event.branch()).isEqualTo("main");
    assertThat(event.link()).isNull();
    assertThat(event.workflowRun()).isNull();
    assertThat(event.fingerprint()).isEqualTo("opsgenie|70413a06-38d6-4c85-92b8-5ebc900d42e2");

    var range = TimeWindowParser.parse(event.timeWindow());
    assertThat(range.start()).isEqualTo(Instant.parse("2026-12-12T10:00:00Z"));
    assertThat(range.end()).isEqualTo(Instant.parse("2026-12-13T11:00:00Z"));
  }

  @Test
  void firstLogLine_isUnderstoodByTheLogParser() throws Exception {
    AlertEvent event = OpsgenieParser.parse(json(withDescription("")), null, null).orElseThrow();
    var entries = new PlainTextLogParser().parse(event.logContent());
    assertThat(entries).hasSize(1);
    assertThat(entries.get(0).level()).isEqualTo("ERROR");
  }

  @Test
  void lowPriorityAlert_isAWarningAndIsoTimesWork() throws Exception {
    String low = CREATED.replace("\"P1\"", "\"P4\"");
    low = low.replace("1797156000000", "\"2026-12-13T15:30:00+05:30\"");
    AlertEvent event = OpsgenieParser.parse(json(low), null, null).orElseThrow();

    assertThat(event.logContent()).startsWith("2026-12-13T10:00:00Z WARN [Opsgenie #1791 P4]");
    assertThat(event.issueDescription()).contains("(priority P4)");
  }

  @Test
  void otherActions_areNotAnalyzed() throws Exception {
    List<String> others = List.of("Acknowledge", "Close", "AddNote", "Delete", "Escalate");
    for (String action : others) {
      String body = CREATED.replace("\"Create\"", "\"" + action + "\"");
      assertThat(OpsgenieParser.parse(json(body), null, null)).isEmpty();
    }
    assertThat(OpsgenieParser.parse(json("{}"), null, null)).isEmpty();
  }

  @Test
  void minimalAlert_stillGivesAnAlert() throws Exception {
    AlertEvent event =
        OpsgenieParser.parse(json("{\"action\":\"create\",\"alert\":{}}"), null, null)
            .orElseThrow();

    assertThat(event.issueDescription()).isEqualTo("Opsgenie alert: alert");
    assertThat(event.logContent()).contains(" ERROR [Opsgenie]: alert").doesNotContain("\n");
    assertThat(event.timeWindow()).isNull();
    assertThat(event.fingerprint()).isNull();
  }

  @Test
  void messageWithLineBreaks_cannotAddLogLines() throws Exception {
    String title = "boom\\n2026-12-13T00:00:00Z ERROR forged";
    String forged = withDescription("").replace("Checkout error rate above 5%", title);
    AlertEvent event = OpsgenieParser.parse(json(forged), null, null).orElseThrow();

    assertThat(event.logContent()).doesNotContain("\n");
    assertThat(event.logContent()).endsWith(": boom 2026-12-13T00:00:00Z ERROR forged");
  }

  @Test
  void longDescription_isCapped() throws Exception {
    String lines = "line\\n".repeat(OpsgenieParser.MAX_DESCRIPTION_LINES + 5);
    AlertEvent event = OpsgenieParser.parse(json(withDescription(lines)), null, null).orElseThrow();

    assertThat(event.logContent().lines().filter("line"::equals).count())
        .isEqualTo(OpsgenieParser.MAX_DESCRIPTION_LINES);
    assertThat(event.logContent()).endsWith("\nWARN 5 more description lines not shown");
  }
}
