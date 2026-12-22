package com.rca.agent.alert;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.rca.agent.config.RcaProperties;
import com.rca.agent.model.RcaRequest;
import com.rca.agent.model.RcaResponse;
import com.rca.agent.service.RcaService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AlertServiceCircleCiTest {

  private static final String SECRET = "circle-secret";

  private RcaProperties properties;
  private RcaService rcaService;
  private SlackNotifier slack;
  private SimpleMeterRegistry meters;
  private AlertService service;

  private final RcaResponse result =
      new RcaResponse(
              "Payment client timeout too low",
              "HIGH",
              List.of(),
              List.of(),
              List.of(),
              List.of("Raise the timeout"),
              Instant.now())
          .withAnalysisId("id-1");

  @BeforeEach
  void setUp() {
    properties = new RcaProperties();
    properties.getAlerts().getCircleci().setSecret(SECRET);
    rcaService = mock(RcaService.class);
    slack = mock(SlackNotifier.class);
    meters = new SimpleMeterRegistry();
    Clock clock = Clock.fixed(Instant.parse("2026-12-22T10:00:00Z"), ZoneOffset.UTC);
    service =
        new AlertService(
            properties,
            rcaService,
            mock(GitHubActionsLogFetcher.class),
            slack,
            meters,
            new DirectExecutorService(),
            clock);
    when(rcaService.analyze(any(), anyString())).thenReturn(result);
  }

  private static byte[] failedWorkflow() {
    return bytes(CircleCiWorkflowParserTest.payload("workflow-completed", "failed"));
  }

  private static byte[] bytes(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  private static String sign(byte[] body) {
    return "v1=" + WebhookSignatures.hmacHex(SECRET, body);
  }

  private double count(String outcome) {
    var counter =
        meters.find("rca.alerts.received").tags("source", "circleci", "outcome", outcome).counter();
    return counter == null ? 0 : counter.count();
  }

  @Test
  void failedWorkflow_isAnalyzedAndPostedToSlack() {
    byte[] body = failedWorkflow();

    WebhookResult answer = service.handleCircleCi("workflow-completed", sign(body), body);

    assertThat(answer.status()).isEqualTo(202);
    assertThat(answer.body()).containsEntry("status", "accepted");
    verify(rcaService)
        .analyze(
            argThat(
                (RcaRequest r) ->
                    r.issueDescription().startsWith("CircleCI workflow 'build-and-test' failed")
                        && r.repoPath().equals("https://github.com/acme/shop")
                        && r.branch().equals("feature/retry")
                        && r.logContent() == null),
            eq("circleci"));
    verify(slack).notifyResult(any(AlertEvent.class), eq(result));
    assertThat(count("accepted")).isEqualTo(1);
  }

  @Test
  void rotatedSecret_anyOfSeveralSignaturesMatches() {
    byte[] body = failedWorkflow();
    String header = "v1=" + WebhookSignatures.hmacHex("old-secret", body) + "," + sign(body);

    assertThat(service.handleCircleCi("workflow-completed", header, body).status()).isEqualTo(202);
    assertThat(WebhookSignatures.verifyCircleCi(SECRET, body, "v1=deadbeef")).isFalse();
    assertThat(WebhookSignatures.verifyCircleCi(SECRET, body, null)).isFalse();
  }

  @Test
  void badOrMissingSignature_isRejected() {
    byte[] body = failedWorkflow();

    assertThat(service.handleCircleCi("workflow-completed", "v1=deadbeef", body).status())
        .isEqualTo(401);
    assertThat(service.handleCircleCi("workflow-completed", null, body).status()).isEqualTo(401);
    assertThat(count("bad_signature")).isEqualTo(2);
    verifyNoInteractions(rcaService);
  }

  @Test
  void withoutASecret_theWebhookIsOff() {
    properties.getAlerts().getCircleci().setSecret("");
    byte[] body = failedWorkflow();

    WebhookResult answer = service.handleCircleCi("workflow-completed", sign(body), body);

    assertThat(answer.status()).isEqualTo(404);
    verifyNoInteractions(rcaService);
  }

  @Test
  void passingWorkflowsAndOtherEvents_areIgnored() {
    byte[] ok = bytes(CircleCiWorkflowParserTest.payload("workflow-completed", "success"));
    assertThat(service.handleCircleCi("workflow-completed", sign(ok), ok).body())
        .containsEntry("status", "ignored");

    byte[] job = bytes(CircleCiWorkflowParserTest.payload("job-completed", "failed"));
    assertThat(service.handleCircleCi("job-completed", sign(job), job).body())
        .containsEntry("status", "ignored");

    byte[] ping = bytes("{\"type\":\"ping\"}");
    assertThat(service.handleCircleCi("ping", sign(ping), ping).body())
        .containsEntry("status", "pong");
    verifyNoInteractions(rcaService);
  }

  @Test
  void malformedJson_isRejected() {
    byte[] body = bytes("not json");

    assertThat(service.handleCircleCi("workflow-completed", sign(body), body).status())
        .isEqualTo(400);
  }

  @Test
  void rerunOfTheSameFailingCommit_isSkipped() {
    byte[] body = failedWorkflow();

    service.handleCircleCi("workflow-completed", sign(body), body);
    WebhookResult again = service.handleCircleCi("workflow-completed", sign(body), body);

    assertThat(again.status()).isEqualTo(200);
    assertThat(again.body()).containsEntry("status", "duplicate");
    verify(rcaService, times(1)).analyze(any(), anyString());
  }

  @Test
  void repoOverride_isAnalyzedInstead() {
    properties.getAlerts().getCircleci().setRepoUrl("https://git.example.com/mirror/shop.git");
    byte[] body = failedWorkflow();

    service.handleCircleCi("workflow-completed", sign(body), body);

    verify(rcaService)
        .analyze(
            argThat(
                (RcaRequest r) -> r.repoPath().equals("https://git.example.com/mirror/shop.git")),
            eq("circleci"));
  }

  @Test
  void oversizedBody_isRejectedWhenEnabled() {
    assertThat(service.rejectOversizedCircleCi().status()).isEqualTo(413);
    properties.getAlerts().getCircleci().setSecret(null);
    assertThat(service.rejectOversizedCircleCi().status()).isEqualTo(404);
  }
}
