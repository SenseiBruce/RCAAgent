package com.rca.agent.alert;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rca.agent.config.RcaProperties;
import com.rca.agent.model.RcaResponse;
import java.time.Instant;
import java.util.List;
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

  /** Lets tests post to the plain-http mock server. */
  private static final class TestableSlack extends SlackNotifier {
    TestableSlack(RcaProperties properties, String url) {
      super(properties);
      properties.getAlerts().getSlack().setWebhookUrl(url);
    }

    @Override
    public boolean isEnabled() {
      return true;
    }
  }
}
