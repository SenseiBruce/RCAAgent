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
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AlertServiceJenkinsTest {

  private static final String TOKEN = "jenkins-token";

  private RcaProperties properties;
  private RcaService rcaService;
  private SlackNotifier slack;
  private SimpleMeterRegistry meters;
  private AlertService service;

  private final RcaResponse result =
      new RcaResponse(
              "Order total rounding changed",
              "HIGH",
              List.of(),
              List.of(),
              List.of(),
              List.of("Restore rounding"),
              Instant.now())
          .withAnalysisId("id-1");

  @BeforeEach
  void setUp() {
    properties = new RcaProperties();
    properties.getAlerts().getJenkins().setToken(TOKEN);
    rcaService = mock(RcaService.class);
    slack = mock(SlackNotifier.class);
    meters = new SimpleMeterRegistry();
    Clock clock = Clock.fixed(Instant.parse("2026-12-22T12:00:00Z"), ZoneOffset.UTC);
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

  private static byte[] build(String phase, String status) {
    return JenkinsBuildParserTest.payload(phase, status).getBytes(StandardCharsets.UTF_8);
  }

  private double count(String outcome) {
    var counter =
        meters.find("rca.alerts.received").tags("source", "jenkins", "outcome", outcome).counter();
    return counter == null ? 0 : counter.count();
  }

  @Test
  void failedBuild_isAnalyzedAndPostedToSlack() {
    byte[] body = build("FINALIZED", "FAILURE");

    WebhookResult answer = service.handleJenkins(null, null, TOKEN, body);

    assertThat(answer.status()).isEqualTo(202);
    assertThat(answer.body()).containsEntry("status", "accepted");
    verify(rcaService)
        .analyze(
            argThat(
                (RcaRequest r) ->
                    r.issueDescription().startsWith("Jenkins build shop #42 failed")
                        && r.repoPath().equals("https://github.com/acme/shop.git")
                        && r.branch().equals("main")
                        && r.logContent().contains("[ERROR] OrderTest:42")),
            eq("jenkins"));
    verify(slack).notifyResult(any(AlertEvent.class), eq(result));
    assertThat(count("accepted")).isEqualTo(1);
  }

  @Test
  void tokenMayComeAsABearerOrAHeader() {
    byte[] body = build("FINALIZED", "FAILURE");
    properties.getAlerts().setDedupWindow(Duration.ZERO);

    assertThat(service.handleJenkins("Bearer " + TOKEN, null, null, body).status()).isEqualTo(202);
    assertThat(service.handleJenkins(null, TOKEN, null, body).status()).isEqualTo(202);
  }

  @Test
  void wrongOrMissingToken_isRejected() {
    byte[] body = build("FINALIZED", "FAILURE");

    assertThat(service.handleJenkins(null, null, "wrong", body).status()).isEqualTo(401);
    assertThat(service.handleJenkins("Bearer wrong", "wrong", null, body).status()).isEqualTo(401);
    assertThat(service.handleJenkins(null, null, null, body).status()).isEqualTo(401);
    assertThat(service.handleJenkins(null, "", " ", body).status()).isEqualTo(401);
    assertThat(count("bad_token")).isEqualTo(4);
    verifyNoInteractions(rcaService);
  }

  @Test
  void withoutAToken_theWebhookIsOff() {
    properties.getAlerts().getJenkins().setToken("");
    byte[] body = build("FINALIZED", "FAILURE");

    assertThat(service.handleJenkins(null, null, "", body).status()).isEqualTo(404);
    verifyNoInteractions(rcaService);
  }

  @Test
  void passingBuildsAndEarlyPhases_areIgnored() {
    byte[] ok = build("FINALIZED", "SUCCESS");
    assertThat(service.handleJenkins(null, null, TOKEN, ok).body())
        .containsEntry("status", "ignored");

    byte[] started = build("STARTED", "FAILURE");
    assertThat(service.handleJenkins(null, null, TOKEN, started).body())
        .containsEntry("status", "ignored");
    assertThat(count("ignored")).isEqualTo(2);
    verifyNoInteractions(rcaService);
  }

  @Test
  void malformedJson_isRejected() {
    byte[] body = "not json".getBytes(StandardCharsets.UTF_8);

    assertThat(service.handleJenkins(null, null, TOKEN, body).status()).isEqualTo(400);
  }

  @Test
  void finalizedNoticeAfterCompleted_isSkipped() {
    service.handleJenkins(null, null, TOKEN, build("COMPLETED", "FAILURE"));
    WebhookResult again = service.handleJenkins(null, null, TOKEN, build("FINALIZED", "FAILURE"));

    assertThat(again.status()).isEqualTo(200);
    assertThat(again.body()).containsEntry("status", "duplicate");
    verify(rcaService, times(1)).analyze(any(), anyString());
  }

  @Test
  void repoOverride_isAnalyzedInstead() {
    properties.getAlerts().getJenkins().setRepoUrl("https://git.example.com/mirror/shop.git");

    service.handleJenkins(null, null, TOKEN, build("FINALIZED", "FAILURE"));

    verify(rcaService)
        .analyze(
            argThat(
                (RcaRequest r) -> r.repoPath().equals("https://git.example.com/mirror/shop.git")),
            eq("jenkins"));
  }

  @Test
  void oversizedBody_isRejectedWhenEnabled() {
    assertThat(service.rejectOversizedJenkins().status()).isEqualTo(413);
    properties.getAlerts().getJenkins().setToken(null);
    assertThat(service.rejectOversizedJenkins().status()).isEqualTo(404);
  }
}
