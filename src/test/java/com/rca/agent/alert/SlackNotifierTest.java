package com.rca.agent.alert;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rca.agent.config.RcaProperties;
import com.rca.agent.history.AnalysisHistoryService;
import com.rca.agent.history.FeedbackVerdict;
import com.rca.agent.model.RcaRequest;
import com.rca.agent.model.RcaResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SlackNotifierTest {

  private MockWebServer server;
  private RcaProperties properties;
  private SlackNotifier slack;

  private final AlertEvent event =
      new AlertEvent(
          "sentry",
          "Sentry alert: <script> & friends",
          null,
          null,
          null,
          null,
          "https://acme.sentry.io/issues/42/",
          null);

  @BeforeEach
  void setUp() throws Exception {
    server = new MockWebServer();
    server.start();
    properties = new RcaProperties();
    slack = new SlackNotifier(properties);
  }

  @AfterEach
  void tearDown() throws Exception {
    server.shutdown();
  }

  private void useMockServer() {
    // The mock server is plain http, which the real notifier refuses to post to.
    properties.getAlerts().getSlack().setWebhookUrl(server.url("/hook").toString());
  }

  @Test
  void disabled_withoutUrlOrWithNonHttpsUrl() {
    assertThat(slack.isEnabled()).isFalse();
    assertThat(slack.notifyFailure(event, "x")).isFalse();
    useMockServer();
    assertThat(slack.isEnabled()).isFalse();
    assertThat(server.getRequestCount()).isZero();
  }

  @Test
  void notifyResult_postsEscapedSummary() throws Exception {
    server.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));
    TestableSlack testable = new TestableSlack(properties, server.url("/hook").toString());

    RcaResponse result =
        new RcaResponse(
                "Null user in login",
                "HIGH",
                List.of(),
                List.of(),
                List.of(),
                List.of("Add a null check", "Add a test"),
                Instant.now())
            .withAnalysisId("id-1");

    assertThat(testable.notifyResult(event, result)).isTrue();

    RecordedRequest request = server.takeRequest();
    assertThat(request.getHeader("Content-Type")).contains("application/json");
    String text = new ObjectMapper().readTree(request.getBody().readUtf8()).path("text").asText();
    assertThat(text)
        .contains("*Root cause analysis* for sentry: Sentry alert: &lt;script&gt; &amp; friends")
        .contains("*Severity:* HIGH")
        .contains("*Root cause:* Null user in login")
        .contains("*First step:* Add a null check")
        .contains("<https://acme.sentry.io/issues/42/|Open the alert>")
        .contains("Analysis id: `id-1`")
        .doesNotContain("Add a test");
  }

  @Test
  void notifyFailure_postsReason_andReportsHttpErrors() throws Exception {
    server.enqueue(new MockResponse().setResponseCode(500));
    TestableSlack testable = new TestableSlack(properties, server.url("/hook").toString());

    assertThat(testable.notifyFailure(event, "LLM down")).isFalse();

    String text =
        new ObjectMapper()
            .readTree(server.takeRequest().getBody().readUtf8())
            .path("text")
            .asText();
    assertThat(text).contains("*Root cause analysis failed*").contains("*Reason:* LLM down");
  }

  @Test
  void unreachableServer_returnsFalse() throws Exception {
    String url = server.url("/hook").toString();
    server.shutdown();
    assertThat(new TestableSlack(properties, url).notifyFailure(event, "x")).isFalse();
  }

  @Test
  void escape_handlesNull() {
    assertThat(SlackNotifier.escape(null)).isEmpty();
  }

  @Test
  void notifyDigest_postsTextAsIs() throws Exception {
    server.enqueue(new MockResponse().setResponseCode(200));

    TestableSlack testable = new TestableSlack(properties, server.url("/hook").toString());

    assertThat(testable.notifyDigest("*Incident digest*")).isTrue();
    assertThat(postedText()).isEqualTo("*Incident digest*");
  }

  private String postedText() throws Exception {
    return new ObjectMapper()
        .readTree(server.takeRequest().getBody().readUtf8())
        .path("text")
        .asText();
  }

  private static RcaResponse response(String rootCause) {
    return new RcaResponse(
        rootCause,
        "HIGH",
        List.of(),
        List.of(),
        List.of(),
        List.of("Raise the pool size"),
        Instant.parse("2026-12-13T10:00:00Z"));
  }

  @Test
  void notifyResult_namesReviewedPastIncidentsThatReadAlike() throws Exception {
    AnalysisHistoryService history =
        new AnalysisHistoryService(
            new RcaProperties.HistoryProperties(),
            Clock.fixed(Instant.parse("2026-12-10T08:00:00Z"), ZoneOffset.UTC));
    RcaResponse past =
        history.save(
            new RcaRequest("Checkout pool exhausted <again>", null, null, null, null, null),
            response("HikariCP connection pool exhausted by slow checkout queries"),
            "api");
    history.recordFeedback(past.analysisId(), FeedbackVerdict.CORRECT, null);
    history.save(
        new RcaRequest("Disk full on workers", null, null, null, null, null),
        response("Log rotation stopped"),
        "api");
    RcaResponse now =
        history.save(
            new RcaRequest("Checkout connection pool exhausted", null, null, null, null, null),
            response("HikariCP connection pool exhausted by slow checkout queries"),
            "alertmanager");
    properties.getAlerts().getSlack().setPublicUrl("https://rca.example.com/");
    server.enqueue(new MockResponse().setResponseCode(200));

    new TestableSlack(properties, server.url("/hook").toString(), history).notifyResult(event, now);

    String text = postedText();
    assertThat(text)
        .contains("*Seen before:*")
        .contains(
            "• Checkout pool exhausted &lt;again&gt; — root cause: HikariCP connection pool"
                + " exhausted by slow checkout queries (2026-12-10, reviewed: correct, `"
                + past.analysisId()
                + "`)")
        .doesNotContain("Disk full")
        .contains(
            "<https://rca.example.com/api/v1/rca/analyses/"
                + now.analysisId()
                + "/postmortem|Postmortem draft>");
  }

  @Test
  void notifyResult_withoutMatchesOrHttpsUrl_addsNothing() throws Exception {
    AnalysisHistoryService history = mock(AnalysisHistoryService.class);
    when(history.similarTo("id-1", SlackNotifier.MAX_SEEN_BEFORE + 3))
        .thenReturn(Optional.of(List.of()));
    properties.getAlerts().getSlack().setPublicUrl("http://rca.example.com");
    server.enqueue(new MockResponse().setResponseCode(200));

    new TestableSlack(properties, server.url("/hook").toString(), history)
        .notifyResult(event, response("x").withAnalysisId("id-1"));

    assertThat(postedText()).doesNotContain("Seen before").doesNotContain("Postmortem");
  }

  @Test
  void notifyResult_stillPostsWhenHistoryFails() throws Exception {
    AnalysisHistoryService history = mock(AnalysisHistoryService.class);
    when(history.similarTo(any(), anyInt())).thenThrow(new IllegalStateException("disk"));
    server.enqueue(new MockResponse().setResponseCode(200));

    assertThat(
            new TestableSlack(properties, server.url("/hook").toString(), history)
                .notifyResult(event, response("x").withAnalysisId("id-1")))
        .isTrue();
    assertThat(postedText()).contains("*Root cause:* x").doesNotContain("Seen before");
  }

  /** Lets tests post to the plain-http mock server. */
  private static final class TestableSlack extends SlackNotifier {
    TestableSlack(RcaProperties properties, String url) {
      this(properties, url, null);
    }

    TestableSlack(RcaProperties properties, String url, AnalysisHistoryService history) {
      super(properties, history);
      properties.getAlerts().getSlack().setWebhookUrl(url);
    }

    @Override
    public boolean isEnabled() {
      return true;
    }
  }
}
