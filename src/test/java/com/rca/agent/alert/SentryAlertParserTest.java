package com.rca.agent.alert;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rca.agent.analyzer.code.CodeContextService;
import com.rca.agent.analyzer.code.FileReference;
import com.rca.agent.analyzer.git.TimeWindowParser;
import com.rca.agent.analyzer.log.PlainTextLogParser;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class SentryAlertParserTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  static final String EVENT_ALERT =
      """
      {
        "action": "triggered",
        "data": {
          "event": {
            "title": "NullPointerException: user is null",
            "culprit": "com.acme.UserService in login",
            "level": "error",
            "datetime": "2026-12-13T10:00:00.123Z",
            "web_url": "https://acme.sentry.io/issues/42/events/abc/",
            "exception": {
              "values": [
                {
                  "type": "NullPointerException",
                  "value": "user is null",
                  "stacktrace": {
                    "frames": [
                      {"filename": "Thread.java", "module": "java.lang", "function": "run", "lineno": 840},
                      {"filename": "AuthController.java", "module": "com.acme.AuthController", "function": "login", "lineno": 31},
                      {"filename": "UserService.java", "module": "com.acme.UserService", "function": "login", "lineno": 42}
                    ]
                  }
                }
              ]
            }
          },
          "triggered_rule": {"label": "Errors in production"}
        }
      }
      """;

  private static JsonNode json(String s) throws Exception {
    return MAPPER.readTree(s);
  }

  @Test
  void eventAlert_buildsStackTraceLogsNewestFrameFirst() throws Exception {
    AlertEvent event =
        SentryAlertParser.parse(
                "event_alert", json(EVENT_ALERT), "https://github.com/acme/shop.git", "main")
            .orElseThrow();

    assertThat(event.source()).isEqualTo("sentry");
    assertThat(event.issueDescription())
        .isEqualTo(
            "Sentry alert: NullPointerException: user is null (in com.acme.UserService in login)."
                + " Rule: Errors in production");
    assertThat(event.repo()).isEqualTo("https://github.com/acme/shop.git");
    assertThat(event.branch()).isEqualTo("main");
    assertThat(event.link()).isEqualTo("https://acme.sentry.io/issues/42/events/abc/");
    assertThat(event.workflowRun()).isNull();
    assertThat(event.logContent().split("\n"))
        .containsExactly(
            "2026-12-13T10:00:00.123Z ERROR NullPointerException: user is null",
            "2026-12-13T10:00:00.123Z ERROR at com.acme.UserService.login(UserService.java:42)",
            "2026-12-13T10:00:00.123Z ERROR at com.acme.AuthController.login(AuthController.java:31)",
            "2026-12-13T10:00:00.123Z ERROR at java.lang.run(Thread.java:840)");

    var range = TimeWindowParser.parse(event.timeWindow());
    assertThat(range.start()).isEqualTo(Instant.parse("2026-12-12T10:00:00.123Z"));
    assertThat(range.end()).isEqualTo(Instant.parse("2026-12-13T11:00:00.123Z"));
  }

  @Test
  void eventAlert_logsAreUnderstoodByExistingAnalyzers() throws Exception {
    AlertEvent event =
        SentryAlertParser.parse("event_alert", json(EVENT_ALERT), null, null).orElseThrow();

    var entries = new PlainTextLogParser().parse(event.logContent());
    assertThat(entries).allMatch(e -> e.level().equals("ERROR"));
    assertThat(entries.getFirst().timestamp()).isEqualTo(Instant.parse("2026-12-13T10:00:00.123Z"));

    List<FileReference> refs = new CodeContextService().extractFileReferences(entries);
    assertThat(refs).contains(new FileReference("UserService.java", 42));
  }

  @Test
  void eventWithoutException_usesTitleAsLogLine() throws Exception {
    String body =
        """
        {"data":{"event":{"title":"Slow query","level":"warning","datetime":"2026-12-13T10:00:00Z"}}}
        """;
    AlertEvent event = SentryAlertParser.parse("event_alert", json(body), null, null).orElseThrow();
    assertThat(event.logContent()).isEqualTo("2026-12-13T10:00:00Z WARN Slow query");
    assertThat(event.issueDescription()).isEqualTo("Sentry alert: Slow query");
    assertThat(event.link()).isNull();
  }

  @Test
  void pythonFrames_keepFilePaths() throws Exception {
    String body =
        """
        {"data":{"event":{"title":"KeyError","level":"fatal","datetime":"2026-12-13T10:00:00Z",
          "exception":{"values":[{"type":"KeyError","stacktrace":{"frames":[
            {"filename":"app/orders.py","function":"total","lineno":17}]}}]}}}}
        """;
    AlertEvent event = SentryAlertParser.parse("event_alert", json(body), null, null).orElseThrow();
    assertThat(event.logContent())
        .isEqualTo(
            "2026-12-13T10:00:00Z FATAL KeyError\n2026-12-13T10:00:00Z FATAL at total(app/orders.py:17)");
  }

  @Test
  void newIssue_becomesAlert() throws Exception {
    String body =
        """
        {"action":"created","data":{"issue":{"title":"TypeError: x is undefined","culprit":"checkout.js",
          "level":"error","firstSeen":"2026-12-13T08:00:00Z","web_url":"https://acme.sentry.io/issues/7/"}}}
        """;
    AlertEvent event = SentryAlertParser.parse("issue", json(body), "repo", null).orElseThrow();
    assertThat(event.issueDescription())
        .isEqualTo("New Sentry issue: TypeError: x is undefined (in checkout.js)");
    assertThat(event.logContent())
        .isEqualTo("2026-12-13T08:00:00Z ERROR TypeError: x is undefined");
    assertThat(event.link()).isEqualTo("https://acme.sentry.io/issues/7/");
    assertThat(event.fingerprint()).isEqualTo("sentry|TypeError: x is undefined|checkout.js");
  }

  @Test
  void issueId_identifiesRepeats() throws Exception {
    String fromRule =
        """
        {"data":{"event":{"title":"Slow query","issue_id":"4242","datetime":"2026-12-13T10:00:00Z"}}}
        """;
    String newIssue =
        """
        {"action":"created","data":{"issue":{"id":"4242","title":"Slow query (renamed)"}}}
        """;
    AlertEvent first =
        SentryAlertParser.parse("event_alert", json(fromRule), null, null).orElseThrow();
    AlertEvent second = SentryAlertParser.parse("issue", json(newIssue), null, null).orElseThrow();
    assertThat(first.fingerprint()).isEqualTo("sentry|issue|4242");
    assertThat(second.fingerprint()).isEqualTo(first.fingerprint());
  }

  @Test
  void otherResourcesAndActions_areIgnored() throws Exception {
    assertThat(
            SentryAlertParser.parse(
                "installation", json("{\"action\":\"created\",\"data\":{}}"), null, null))
        .isEmpty();
    assertThat(
            SentryAlertParser.parse(
                "issue", json("{\"action\":\"resolved\",\"data\":{\"issue\":{}}}"), null, null))
        .isEmpty();
    assertThat(SentryAlertParser.parse("event_alert", json("{\"data\":{}}"), null, null)).isEmpty();
    assertThat(SentryAlertParser.parse(null, json(EVENT_ALERT), null, null)).isEmpty();
  }
}
