package com.rca.agent.alert;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rca.agent.analyzer.git.TimeWindowParser;
import com.rca.agent.analyzer.log.PlainTextLogParser;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class AlertmanagerParserTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  static final String FIRING =
      """
      {
        "version": "4",
        "groupKey": "{}:{alertname=\\"HighErrorRate\\"}",
        "status": "firing",
        "receiver": "rca",
        "groupLabels": {"alertname": "HighErrorRate"},
        "commonLabels": {"alertname": "HighErrorRate", "job": "api", "severity": "critical"},
        "commonAnnotations": {"summary": "More than 5% of API requests fail"},
        "externalURL": "https://alertmanager.example.com",
        "alerts": [
          {
            "status": "firing",
            "labels": {"alertname": "HighErrorRate", "job": "api", "instance": "api-1:8080",
                       "severity": "critical"},
            "annotations": {"summary": "More than 5% of API requests fail",
                            "description": "Error rate is 7.2% on api-1"},
            "startsAt": "2026-12-13T10:00:00.123456789Z",
            "endsAt": "0001-01-01T00:00:00Z",
            "generatorURL": "https://prometheus.example.com/graph?g0.expr=rate",
            "fingerprint": "bbb"
          },
          {
            "status": "firing",
            "labels": {"alertname": "HighErrorRate", "job": "api", "instance": "api-2:8080",
                       "severity": "critical"},
            "annotations": {"summary": "More than 5% of API requests fail"},
            "startsAt": "2026-12-13T10:02:00Z",
            "endsAt": "0001-01-01T00:00:00Z",
            "generatorURL": "https://prometheus.example.com/graph?g0.expr=rate",
            "fingerprint": "aaa"
          },
          {
            "status": "resolved",
            "labels": {"alertname": "HighErrorRate", "job": "api", "instance": "api-3:8080"},
            "startsAt": "2026-12-13T09:00:00Z",
            "fingerprint": "ccc"
          }
        ]
      }
      """;

  private static JsonNode json(String s) throws Exception {
    return MAPPER.readTree(s);
  }

  @Test
  void firingGroup_becomesOneAlert() throws Exception {
    AlertEvent event =
        AlertmanagerParser.parse(json(FIRING), "https://github.com/acme/shop.git", "main")
            .orElseThrow();

    assertThat(event.source()).isEqualTo("alertmanager");
    assertThat(event.issueDescription())
        .isEqualTo(
            "Prometheus alert 'HighErrorRate' firing for 2 targets (job=api), severity critical:"
                + " More than 5% of API requests fail");
    assertThat(event.logContent())
        .isEqualTo(
            "2026-12-13T10:00:00.123456789Z ERROR [HighErrorRate] instance=api-1:8080 job=api:"
                + " More than 5% of API requests fail\n"
                + "2026-12-13T10:02:00Z ERROR [HighErrorRate] instance=api-2:8080 job=api:"
                + " More than 5% of API requests fail");
    assertThat(event.repo()).isEqualTo("https://github.com/acme/shop.git");
    assertThat(event.branch()).isEqualTo("main");
    assertThat(event.link()).isEqualTo("https://prometheus.example.com/graph?g0.expr=rate");
    assertThat(event.workflowRun()).isNull();
    assertThat(event.fingerprint())
        .isEqualTo("alertmanager|{}:{alertname=\"HighErrorRate\"}|aaa,bbb");

    var range = TimeWindowParser.parse(event.timeWindow());
    assertThat(range.start()).isEqualTo(Instant.parse("2026-12-12T10:00:00.123456789Z"));
    assertThat(range.end()).isEqualTo(Instant.parse("2026-12-13T11:02:00Z"));
  }

  @Test
  void logLines_areUnderstoodByTheLogParser() throws Exception {
    AlertEvent event = AlertmanagerParser.parse(json(FIRING), null, null).orElseThrow();
    var entries = new PlainTextLogParser().parse(event.logContent());
    assertThat(entries).hasSize(2);
    assertThat(entries.get(0).level()).isEqualTo("ERROR");
  }

  @Test
  void resolvedGroupOrNoFiringAlerts_areIgnored() throws Exception {
    String resolved =
        """
        {"status":"resolved","alerts":[{"status":"resolved","labels":{"alertname":"A"}}]}
        """;
    assertThat(AlertmanagerParser.parse(json(resolved), null, null)).isEmpty();
    String noneFiring =
        """
        {"status":"firing","alerts":[{"status":"resolved","labels":{"alertname":"A"}}]}
        """;
    assertThat(AlertmanagerParser.parse(json(noneFiring), null, null)).isEmpty();
    assertThat(AlertmanagerParser.parse(json("{\"status\":\"firing\"}"), null, null)).isEmpty();
  }

  @Test
  void singleAlert_withWarningAndNoCommonAnnotations() throws Exception {
    String body =
        """
        {"status":"firing","groupKey":"g",
         "commonLabels":{"alertname":"DiskFilling","severity":"warning","service":"db"},
         "alerts":[{"status":"firing","labels":{"alertname":"DiskFilling","severity":"warning",
           "service":"db"},"annotations":{"description":"Disk 91% full"},
           "startsAt":"2026-12-13T08:00:00+05:30","generatorURL":"javascript:alert(1)"}]}
        """;
    AlertEvent event = AlertmanagerParser.parse(json(body), null, null).orElseThrow();
    assertThat(event.issueDescription())
        .isEqualTo(
            "Prometheus alert 'DiskFilling' firing (service=db), severity warning: Disk 91% full");
    assertThat(event.logContent())
        .isEqualTo("2026-12-13T02:30:00Z WARN [DiskFilling] service=db: Disk 91% full");
    assertThat(event.link()).isNull();
    assertThat(event.fingerprint())
        .isEqualTo("alertmanager|g|{alertname=DiskFilling, service=db, severity=warning}");
  }

  @Test
  void labelsWithLineBreaks_cannotAddLogLines() throws Exception {
    String body =
        """
        {"status":"firing","alerts":[{"status":"firing",
          "labels":{"alertname":"A","pod":"p\\n2026-12-13T00:00:00Z ERROR forged"},
          "annotations":{"summary":"line one\\r\\nline two"},"startsAt":"2026-12-13T10:00:00Z"}]}
        """;
    AlertEvent event = AlertmanagerParser.parse(json(body), null, null).orElseThrow();
    assertThat(event.logContent()).doesNotContain("\n");
    assertThat(event.logContent()).contains("pod=p 2026-12-13T00:00:00Z ERROR forged");
    assertThat(event.logContent()).endsWith(": line one line two");
  }

  @Test
  void missingTimes_leaveTheWindowOpen() throws Exception {
    String body =
        """
        {"status":"firing","alerts":[{"status":"firing","labels":{},"startsAt":"not a time"}]}
        """;
    AlertEvent event = AlertmanagerParser.parse(json(body), null, null).orElseThrow();
    assertThat(event.issueDescription()).isEqualTo("Prometheus alert 'alert' firing");
    assertThat(event.timeWindow()).isNull();
    assertThat(event.logContent()).contains(" ERROR [alert]");
  }

  @Test
  void manyAlerts_areCapped() throws Exception {
    StringBuilder alerts = new StringBuilder();
    for (int i = 0; i < AlertmanagerParser.MAX_ALERTS + 5; i++) {
      if (i > 0) alerts.append(',');
      alerts
          .append("{\"status\":\"firing\",\"labels\":{\"alertname\":\"A\",\"pod\":\"p")
          .append(i)
          .append("\"},\"startsAt\":\"2026-12-13T10:00:00Z\",\"fingerprint\":\"f")
          .append(i)
          .append("\"}");
    }
    String body = "{\"status\":\"firing\",\"alerts\":[" + alerts + "]}";
    AlertEvent event = AlertmanagerParser.parse(json(body), null, null).orElseThrow();
    String[] lines = event.logContent().split("\n");
    assertThat(lines).hasSize(AlertmanagerParser.MAX_ALERTS + 1);
    assertThat(lines[lines.length - 1]).endsWith("WARN 5 more firing alerts not shown");
    assertThat(event.issueDescription()).contains("firing for 55 targets");
  }
}
