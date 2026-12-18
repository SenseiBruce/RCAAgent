package com.rca.agent.alert;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rca.agent.analyzer.git.TimeWindowParser;
import com.rca.agent.analyzer.log.PlainTextLogParser;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class PagerDutyParserTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  static final String TRIGGERED =
      """
      {
        "event": {
          "id": "01DEN7KFHN5G6VPN3C8R5NQYWK",
          "event_type": "incident.triggered",
          "resource_type": "incident",
          "occurred_at": "2026-12-13T10:00:05.000Z",
          "data": {
            "id": "PGR0VU2",
            "type": "incident",
            "self": "https://api.pagerduty.com/incidents/PGR0VU2",
            "html_url": "https://acme.pagerduty.com/incidents/PGR0VU2",
            "number": 42,
            "status": "triggered",
            "title": "Checkout error rate above 5%",
            "created_at": "2026-12-13T10:00:00Z",
            "urgency": "high",
            "service": {"id": "PF9KMXH", "summary": "Orders API", "type": "service_reference"},
            "priority": {"id": "PSO4RTM", "summary": "P1", "type": "priority_reference"}
          }
        }
      }
      """;

  private static JsonNode json(String s) throws Exception {
    return MAPPER.readTree(s);
  }

  @Test
  void triggeredIncident_becomesOneAlert() throws Exception {
    AlertEvent event =
        PagerDutyParser.parse(json(TRIGGERED), "https://github.com/acme/shop.git", "main")
            .orElseThrow();

    assertThat(event.source()).isEqualTo("pagerduty");
    assertThat(event.issueDescription())
        .isEqualTo(
            "PagerDuty incident triggered on Orders API (priority P1, high urgency):"
                + " Checkout error rate above 5%");
    assertThat(event.logContent())
        .isEqualTo(
            "2026-12-13T10:00:00Z ERROR [PagerDuty #42 P1] service=Orders API urgency=high:"
                + " Checkout error rate above 5%");
    assertThat(event.repo()).isEqualTo("https://github.com/acme/shop.git");
    assertThat(event.branch()).isEqualTo("main");
    assertThat(event.link()).isEqualTo("https://acme.pagerduty.com/incidents/PGR0VU2");
    assertThat(event.workflowRun()).isNull();
    assertThat(event.fingerprint()).isEqualTo("pagerduty|PGR0VU2|incident.triggered");

    var range = TimeWindowParser.parse(event.timeWindow());
    assertThat(range.start()).isEqualTo(Instant.parse("2026-12-12T10:00:00Z"));
    assertThat(range.end()).isEqualTo(Instant.parse("2026-12-13T11:00:00Z"));
  }

  @Test
  void logLine_isUnderstoodByTheLogParser() throws Exception {
    AlertEvent event = PagerDutyParser.parse(json(TRIGGERED), null, null).orElseThrow();
    var entries = new PlainTextLogParser().parse(event.logContent());
    assertThat(entries).hasSize(1);
    assertThat(entries.get(0).level()).isEqualTo("ERROR");
  }

  @Test
  void reopenedIncident_usesWhenItWasReopened() throws Exception {
    String reopened = TRIGGERED.replace("incident.triggered", "incident.reopened");
    reopened = reopened.replace("\"urgency\": \"high\"", "\"urgency\": \"low\"");
    AlertEvent event = PagerDutyParser.parse(json(reopened), null, null).orElseThrow();

    assertThat(event.issueDescription()).startsWith("PagerDuty incident reopened on Orders API");
    assertThat(event.logContent()).startsWith("2026-12-13T10:00:05Z WARN [PagerDuty #42 P1]");
    assertThat(event.fingerprint()).isEqualTo("pagerduty|PGR0VU2|incident.reopened");
  }

  @Test
  void otherEventsAndPing_areNotAnalyzed() throws Exception {
    List<String> others =
        List.of("incident.acknowledged", "incident.resolved", "incident.annotated");
    for (String type : others) {
      String body = TRIGGERED.replace("incident.triggered", type);
      assertThat(PagerDutyParser.parse(json(body), null, null)).isEmpty();
    }
    JsonNode ping = json("{\"event\":{\"event_type\":\"pagey.ping\",\"data\":{}}}");
    assertThat(PagerDutyParser.isPing(ping)).isTrue();
    assertThat(PagerDutyParser.parse(ping, null, null)).isEmpty();
    assertThat(PagerDutyParser.isPing(json(TRIGGERED))).isFalse();
    assertThat(PagerDutyParser.parse(json("{}"), null, null)).isEmpty();
  }

  @Test
  void minimalIncident_stillGivesAnAlert() throws Exception {
    String minimal =
        """
        {"event":{"event_type":"incident.triggered","data":{"type":"incident",
          "html_url":"javascript:alert(1)"}}}
        """;
    AlertEvent event = PagerDutyParser.parse(json(minimal), null, null).orElseThrow();
    assertThat(event.issueDescription()).isEqualTo("PagerDuty incident triggered: incident");
    assertThat(event.logContent()).contains(" ERROR [PagerDuty]: incident");
    assertThat(event.link()).isNull();
    assertThat(event.timeWindow()).isNull();
    assertThat(event.fingerprint()).isNull();
  }

  @Test
  void titleWithLineBreaks_cannotAddLogLines() throws Exception {
    String title = "boom\\n2026-12-13T00:00:00Z ERROR forged\\r\\nmore";
    String forged = TRIGGERED.replace("Checkout error rate above 5%", title);
    AlertEvent event = PagerDutyParser.parse(json(forged), null, null).orElseThrow();
    assertThat(event.logContent()).doesNotContain("\n");
    assertThat(event.logContent()).endsWith(": boom 2026-12-13T00:00:00Z ERROR forged more");
  }
}
