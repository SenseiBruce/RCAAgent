package com.rca.agent.alert;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AlertServiceTest {

  private static final String GH_SECRET = "gh-secret";
  private static final String SENTRY_SECRET = "sentry-secret";
  private static final String AM_TOKEN = "am-token";
  private static final String PD_SECRET = "pd-secret";
  private static final String GENERIC_SECRET = "generic-secret";
  private static final String OG_TOKEN = "og-token";
  private static final String GL_TOKEN = "gl-token";

  private RcaProperties properties;
  private RcaService rcaService;
  private GitHubActionsLogFetcher logFetcher;
  private SlackNotifier slack;
  private DirectExecutorService executor;
  private SimpleMeterRegistry meters;
  private AlertService service;
  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-13T10:00:00Z"));

  private final RcaResponse result =
      new RcaResponse(
              "Null user",
              "HIGH",
              List.of(),
              List.of(),
              List.of(),
              List.of("Add a check"),
              Instant.now())
          .withAnalysisId("id-1");

  @BeforeEach
  void setUp() {
    properties = new RcaProperties();
    properties.getAlerts().getGithub().setSecret(GH_SECRET);
    properties.getAlerts().getSentry().setSecret(SENTRY_SECRET);
    properties.getAlerts().getAlertmanager().setToken(AM_TOKEN);
    properties.getAlerts().getPagerduty().setSecret(PD_SECRET);
    properties.getAlerts().getGeneric().setSecret(GENERIC_SECRET);
    properties.getAlerts().getOpsgenie().setToken(OG_TOKEN);
    properties.getAlerts().getGitlab().setToken(GL_TOKEN);
    rcaService = mock(RcaService.class);
    logFetcher = mock(GitHubActionsLogFetcher.class);
    slack = mock(SlackNotifier.class);
    executor = new DirectExecutorService();
    meters = new SimpleMeterRegistry();
    service = new AlertService(properties, rcaService, logFetcher, slack, meters, executor, clock);
    when(rcaService.analyze(any(), anyString())).thenReturn(result);
  }

  private static byte[] bytes(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  private static String ghSig(byte[] body) {
    return "sha256=" + WebhookSignatures.hmacHex(GH_SECRET, body);
  }

  private double count(String source, String outcome) {
    var counter =
        meters.find("rca.alerts.received").tags("source", source, "outcome", outcome).counter();
    return counter == null ? 0 : counter.count();
  }

  @Test
  void github_failedRun_fetchesLogsAnalyzesAndPostsToSlack() {
    byte[] body = bytes(GitHubWorkflowRunParserTest.payload("completed", "failure"));
    when(logFetcher.fetchFailedJobLogs(new AlertEvent.WorkflowRun("acme/shop", 123456789L)))
        .thenReturn("2026-12-13T10:00:00Z ERROR test failed");

    WebhookResult answer = service.handleGitHub("workflow_run", ghSig(body), body);

    assertThat(answer.status()).isEqualTo(202);
    assertThat(answer.body()).containsEntry("status", "accepted");
    verify(rcaService)
        .analyze(
            argThat(
                (RcaRequest r) ->
                    r.issueDescription().contains("'CI' failure in acme/shop")
                        && r.logContent().equals("2026-12-13T10:00:00Z ERROR test failed")
                        && r.repoPath().equals("https://github.com/acme/shop.git")
                        && r.branch().equals("feature/login")),
            eq("github-actions"));
    verify(slack).notifyResult(any(AlertEvent.class), eq(result));
    assertThat(count("github-actions", "accepted")).isEqualTo(1);
  }

  @Test
  void github_ping_returnsPong() {
    byte[] body = bytes("{\"zen\":\"hi\"}");
    WebhookResult answer = service.handleGitHub("ping", ghSig(body), body);
    assertThat(answer.status()).isEqualTo(200);
    assertThat(answer.body()).containsEntry("status", "pong");
    verifyNoInteractions(rcaService);
  }

  @Test
  void github_otherEventsAndSuccessfulRuns_areIgnored() {
    byte[] push = bytes("{}");
    assertThat(service.handleGitHub("push", ghSig(push), push).body())
        .containsEntry("status", "ignored");

    byte[] ok = bytes(GitHubWorkflowRunParserTest.payload("completed", "success"));
    WebhookResult answer = service.handleGitHub("workflow_run", ghSig(ok), ok);
    assertThat(answer.status()).isEqualTo(200);
    assertThat(answer.body()).containsEntry("status", "ignored");
    verifyNoInteractions(rcaService);
  }

  @Test
  void github_badSignature_isRejected() {
    byte[] body = bytes(GitHubWorkflowRunParserTest.payload("completed", "failure"));
    WebhookResult answer = service.handleGitHub("workflow_run", "sha256=deadbeef", body);
    assertThat(answer.status()).isEqualTo(401);
    assertThat(answer.body()).containsEntry("code", "BadSignature");
    assertThat(service.handleGitHub("workflow_run", null, body).status()).isEqualTo(401);
    verifyNoInteractions(rcaService);
    assertThat(count("github-actions", "bad_signature")).isEqualTo(2);
  }

  @Test
  void github_withoutSecret_isDisabled() {
    properties.getAlerts().getGithub().setSecret(" ");
    byte[] body = bytes("{}");
    WebhookResult answer = service.handleGitHub("workflow_run", ghSig(body), body);
    assertThat(answer.status()).isEqualTo(404);
    assertThat(answer.body()).containsEntry("code", "WebhookDisabled");
  }

  @Test
  void github_emptyOversizedOrMalformedBodies_areRejected() {
    assertThat(service.handleGitHub("workflow_run", "sha256=x", null).status()).isEqualTo(400);
    assertThat(service.handleGitHub("workflow_run", "sha256=x", new byte[0]).status())
        .isEqualTo(400);
    assertThat(
            service
                .handleGitHub("workflow_run", "sha256=x", new byte[AlertService.MAX_BODY_BYTES + 1])
                .status())
        .isEqualTo(413);

    byte[] notJson = bytes("not json");
    WebhookResult answer = service.handleGitHub("workflow_run", ghSig(notJson), notJson);
    assertThat(answer.status()).isEqualTo(400);
    assertThat(answer.body()).containsEntry("code", "MalformedJson");

    byte[] array = bytes("[1,2]");
    assertThat(service.handleGitHub("workflow_run", ghSig(array), array).status()).isEqualTo(400);
  }

  @Test
  void queueFull_returns503() {
    executor.reject = true;
    byte[] body = bytes(GitHubWorkflowRunParserTest.payload("completed", "failure"));
    WebhookResult answer = service.handleGitHub("workflow_run", ghSig(body), body);
    assertThat(answer.status()).isEqualTo(503);
    assertThat(answer.body()).containsEntry("code", "Busy");
    verifyNoInteractions(rcaService);
  }

  @Test
  void analysisFailure_isPostedToSlack() {
    when(rcaService.analyze(any(), anyString())).thenThrow(new IllegalStateException("LLM down"));
    byte[] body = bytes(GitHubWorkflowRunParserTest.payload("completed", "failure"));

    WebhookResult answer = service.handleGitHub("workflow_run", ghSig(body), body);

    assertThat(answer.status()).isEqualTo(202);
    verify(slack).notifyFailure(any(AlertEvent.class), eq("LLM down"));
    verify(slack, never()).notifyResult(any(), any());
  }

  @Test
  void results_andFailures_areAlsoPostedToTeams() {
    TeamsNotifier teams = mock(TeamsNotifier.class);
    service.setTeams(teams);
    byte[] body = bytes(GitHubWorkflowRunParserTest.payload("completed", "failure"));

    service.handleGitHub("workflow_run", ghSig(body), body);

    verify(teams).notifyResult(any(AlertEvent.class), eq(result));
    verify(slack).notifyResult(any(AlertEvent.class), eq(result));

    when(rcaService.analyze(any(), anyString())).thenThrow(new IllegalStateException("LLM down"));
    byte[] other = bytes(OpsgenieParserTest.CREATED);
    service.handleOpsgenie("Bearer " + OG_TOKEN, other);

    verify(teams).notifyFailure(any(AlertEvent.class), eq("LLM down"));
    verify(slack).notifyFailure(any(AlertEvent.class), eq("LLM down"));
  }

  @Test
  void sentry_eventAlert_usesConfiguredRepoAndBranch() {
    properties.getAlerts().getSentry().setRepoUrl("https://github.com/acme/shop.git");
    properties.getAlerts().getSentry().setBranch("release");
    byte[] body = bytes(SentryAlertParserTest.EVENT_ALERT);

    WebhookResult answer =
        service.handleSentry("event_alert", WebhookSignatures.hmacHex(SENTRY_SECRET, body), body);

    assertThat(answer.status()).isEqualTo(202);
    verify(rcaService)
        .analyze(
            argThat(
                (RcaRequest r) ->
                    r.repoPath().equals("https://github.com/acme/shop.git")
                        && r.branch().equals("release")
                        && r.logContent().contains("UserService.java:42")),
            eq("sentry"));
    verifyNoInteractions(logFetcher);
    verify(slack).notifyResult(any(AlertEvent.class), eq(result));
  }

  @Test
  void sentry_fallsBackToDefaultRepoUrl() {
    properties.getGit().setRepoUrl("https://github.com/acme/default.git");
    byte[] body = bytes(SentryAlertParserTest.EVENT_ALERT);

    service.handleSentry("event_alert", WebhookSignatures.hmacHex(SENTRY_SECRET, body), body);

    verify(rcaService)
        .analyze(
            argThat((RcaRequest r) -> "https://github.com/acme/default.git".equals(r.repoPath())),
            eq("sentry"));
  }

  @Test
  void sentry_badSignatureOrIgnoredResource() {
    byte[] body = bytes(SentryAlertParserTest.EVENT_ALERT);
    assertThat(service.handleSentry("event_alert", "00", body).status()).isEqualTo(401);

    byte[] install = bytes("{\"action\":\"created\",\"data\":{}}");
    WebhookResult answer =
        service.handleSentry(
            "installation", WebhookSignatures.hmacHex(SENTRY_SECRET, install), install);
    assertThat(answer.status()).isEqualTo(200);
    assertThat(answer.body()).containsEntry("status", "ignored");

    byte[] bad = bytes("{oops");
    assertThat(
            service
                .handleSentry("event_alert", WebhookSignatures.hmacHex(SENTRY_SECRET, bad), bad)
                .status())
        .isEqualTo(400);
    verifyNoInteractions(rcaService);
  }

  @Test
  void sentry_withoutSecret_isDisabled() {
    properties.getAlerts().getSentry().setSecret(null);
    assertThat(service.handleSentry("event_alert", "x", bytes("{}")).status()).isEqualTo(404);
  }

  @Test
  void shutdown_stopsExecutor() {
    service.shutdown();
    assertThat(executor.isShutdown()).isTrue();
  }

  @Test
  void springConstructor_buildsBoundedPool() throws Exception {
    AlertService real =
        new AlertService(properties, rcaService, logFetcher, slack, new SimpleMeterRegistry());
    byte[] body = bytes(GitHubWorkflowRunParserTest.payload("completed", "failure"));
    assertThat(real.handleGitHub("workflow_run", ghSig(body), body).status()).isEqualTo(202);
    real.shutdown();
    verify(rcaService, org.mockito.Mockito.timeout(5000)).analyze(any(), eq("github-actions"));
  }

  @Test
  void oversized_isRejectedAndCountedOrReportedAsDisabled() {
    assertThat(service.rejectOversizedGitHub().status()).isEqualTo(413);
    assertThat(service.rejectOversizedSentry().status()).isEqualTo(413);
    assertThat(count("github-actions", "too_large")).isEqualTo(1);
    assertThat(count("sentry", "too_large")).isEqualTo(1);

    properties.getAlerts().getGithub().setSecret("");
    assertThat(service.rejectOversizedGitHub().status()).isEqualTo(404);
    verify(rcaService, never()).analyze(any(), anyString());
  }

  @Test
  void github_repeatOfSameFailure_isSkippedWithinWindow() {
    byte[] body = bytes(GitHubWorkflowRunParserTest.payload("completed", "failure"));
    assertThat(service.handleGitHub("workflow_run", ghSig(body), body).status()).isEqualTo(202);

    clock.advance(Duration.ofMinutes(10));
    WebhookResult repeat = service.handleGitHub("workflow_run", ghSig(body), body);

    assertThat(repeat.status()).isEqualTo(200);
    assertThat(repeat.body()).containsEntry("status", "duplicate");
    assertThat(repeat.body().get("reason").toString()).contains("2026-12-13T10:00:00Z");
    verify(rcaService, times(1)).analyze(any(), anyString());
    assertThat(count("github-actions", "duplicate")).isEqualTo(1);
  }

  @Test
  void github_repeatAfterWindow_isAnalyzedAgain() {
    byte[] body = bytes(GitHubWorkflowRunParserTest.payload("completed", "failure"));
    service.handleGitHub("workflow_run", ghSig(body), body);

    clock.advance(Duration.ofMinutes(30));
    assertThat(service.handleGitHub("workflow_run", ghSig(body), body).status()).isEqualTo(202);
    verify(rcaService, times(2)).analyze(any(), anyString());
  }

  @Test
  void github_newCommit_isNotARepeat() {
    byte[] first = bytes(GitHubWorkflowRunParserTest.payload("completed", "failure"));
    byte[] second =
        bytes(
            GitHubWorkflowRunParserTest.payload("completed", "failure")
                .replace("0123456789abcdef0123", "fedcba98765432100000"));
    service.handleGitHub("workflow_run", ghSig(first), first);

    assertThat(service.handleGitHub("workflow_run", ghSig(second), second).status()).isEqualTo(202);
    verify(rcaService, times(2)).analyze(any(), anyString());
  }

  @Test
  void failedAnalysis_letsTheNextCopyThrough() {
    when(rcaService.analyze(any(), anyString()))
        .thenThrow(new IllegalStateException("LLM down"))
        .thenReturn(result);
    byte[] body = bytes(GitHubWorkflowRunParserTest.payload("completed", "failure"));
    service.handleGitHub("workflow_run", ghSig(body), body);

    assertThat(service.handleGitHub("workflow_run", ghSig(body), body).status()).isEqualTo(202);
    verify(slack).notifyResult(any(AlertEvent.class), eq(result));
  }

  @Test
  void fullQueue_letsTheNextCopyThrough() {
    byte[] body = bytes(GitHubWorkflowRunParserTest.payload("completed", "failure"));
    executor.reject = true;
    assertThat(service.handleGitHub("workflow_run", ghSig(body), body).status()).isEqualTo(503);

    executor.reject = false;
    assertThat(service.handleGitHub("workflow_run", ghSig(body), body).status()).isEqualTo(202);
  }

  @Test
  void zeroWindow_turnsDedupOff() {
    properties.getAlerts().setDedupWindow(Duration.ZERO);
    byte[] body = bytes(GitHubWorkflowRunParserTest.payload("completed", "failure"));
    service.handleGitHub("workflow_run", ghSig(body), body);
    assertThat(service.handleGitHub("workflow_run", ghSig(body), body).status()).isEqualTo(202);
    verify(rcaService, times(2)).analyze(any(), anyString());
  }

  @Test
  void sentry_repeatOfSameIssue_isSkipped() {
    byte[] body = bytes(SentryAlertParserTest.EVENT_ALERT);
    String sig = WebhookSignatures.hmacHex(SENTRY_SECRET, body);
    service.handleSentry("event_alert", sig, body);

    WebhookResult repeat = service.handleSentry("event_alert", sig, body);
    assertThat(repeat.status()).isEqualTo(200);
    assertThat(repeat.body()).containsEntry("status", "duplicate");
    verify(rcaService, times(1)).analyze(any(), eq("sentry"));
  }

  @Test
  void sentry_withoutIssueId_isNeverTreatedAsARepeat() {
    byte[] body = bytes(SentryAlertParserTest.EVENT_ALERT.replace("\"issue_id\": \"42\",", ""));
    String sig = WebhookSignatures.hmacHex(SENTRY_SECRET, body);
    service.handleSentry("event_alert", sig, body);

    assertThat(service.handleSentry("event_alert", sig, body).status()).isEqualTo(202);
    verify(rcaService, times(2)).analyze(any(), eq("sentry"));
  }

  @Test
  void alertmanager_firingGroup_isAnalyzedAgainstConfiguredRepo() {
    properties.getAlerts().getAlertmanager().setRepoUrl("https://github.com/acme/api.git");
    properties.getAlerts().getAlertmanager().setBranch("prod");
    byte[] body = bytes(AlertmanagerParserTest.FIRING);

    WebhookResult answer = service.handleAlertmanager("Bearer " + AM_TOKEN, body);

    assertThat(answer.status()).isEqualTo(202);
    verify(rcaService)
        .analyze(
            argThat(
                (RcaRequest r) ->
                    r.issueDescription().startsWith("Prometheus alert 'HighErrorRate'")
                        && r.logContent().contains("instance=api-2:8080")
                        && r.repoPath().equals("https://github.com/acme/api.git")
                        && r.branch().equals("prod")),
            eq("alertmanager"));
    verifyNoInteractions(logFetcher);
    verify(slack).notifyResult(any(AlertEvent.class), eq(result));
    assertThat(count("alertmanager", "accepted")).isEqualTo(1);
  }

  @Test
  void alertmanager_resendOfSameGroup_isSkipped() {
    properties.getGit().setRepoUrl("https://github.com/acme/default.git");
    byte[] body = bytes(AlertmanagerParserTest.FIRING);
    service.handleAlertmanager("Bearer " + AM_TOKEN, body);

    WebhookResult repeat = service.handleAlertmanager("bearer " + AM_TOKEN, body);

    assertThat(repeat.body()).containsEntry("status", "duplicate");
    verify(rcaService, times(1))
        .analyze(
            argThat((RcaRequest r) -> "https://github.com/acme/default.git".equals(r.repoPath())),
            eq("alertmanager"));
  }

  @Test
  void alertmanager_badTokenResolvedOrMalformed() {
    byte[] body = bytes(AlertmanagerParserTest.FIRING);
    WebhookResult wrong = service.handleAlertmanager("Bearer nope", body);
    assertThat(wrong.status()).isEqualTo(401);
    assertThat(wrong.body()).containsEntry("code", "BadToken");
    assertThat(service.handleAlertmanager(null, body).status()).isEqualTo(401);
    assertThat(service.handleAlertmanager(AM_TOKEN, body).status()).isEqualTo(401);
    assertThat(count("alertmanager", "bad_token")).isEqualTo(3);

    byte[] resolved = bytes("{\"status\":\"resolved\",\"alerts\":[]}");
    WebhookResult ignored = service.handleAlertmanager("Bearer " + AM_TOKEN, resolved);
    assertThat(ignored.status()).isEqualTo(200);
    assertThat(ignored.body()).containsEntry("status", "ignored");

    byte[] bad = bytes("{oops");
    assertThat(service.handleAlertmanager("Bearer " + AM_TOKEN, bad).status()).isEqualTo(400);
    verifyNoInteractions(rcaService);
  }

  @Test
  void alertmanager_withoutTokenIsDisabledAndOversizedIsRejected() {
    assertThat(service.rejectOversizedAlertmanager().status()).isEqualTo(413);
    properties.getAlerts().getAlertmanager().setToken(" ");
    assertThat(service.handleAlertmanager("Bearer  ", bytes("{}")).status()).isEqualTo(404);
    assertThat(service.rejectOversizedAlertmanager().status()).isEqualTo(404);
  }

  private static String pdSig(byte[] body) {
    return "v1=" + WebhookSignatures.hmacHex(PD_SECRET, body);
  }

  @Test
  void pagerduty_triggeredIncident_isAnalyzedAgainstConfiguredRepo() {
    properties.getAlerts().getPagerduty().setRepoUrl("https://github.com/acme/orders.git");
    properties.getAlerts().getPagerduty().setBranch("prod");
    byte[] body = bytes(PagerDutyParserTest.TRIGGERED);

    WebhookResult answer = service.handlePagerDuty(pdSig(body), body);

    assertThat(answer.status()).isEqualTo(202);
    assertThat(answer.body()).containsEntry("source", "pagerduty");
    verify(rcaService)
        .analyze(
            argThat(
                (RcaRequest r) ->
                    r.issueDescription().startsWith("PagerDuty incident triggered on Orders API")
                        && r.logContent().contains("[PagerDuty #42 P1]")
                        && r.repoPath().equals("https://github.com/acme/orders.git")
                        && r.branch().equals("prod")),
            eq("pagerduty"));
    verifyNoInteractions(logFetcher);
    verify(slack).notifyResult(any(AlertEvent.class), eq(result));
    assertThat(count("pagerduty", "accepted")).isEqualTo(1);
  }

  @Test
  void pagerduty_redeliveryIsSkippedAndRotatedSecretIsAccepted() {
    properties.getGit().setRepoUrl("https://github.com/acme/default.git");
    byte[] body = bytes(PagerDutyParserTest.TRIGGERED);
    service.handlePagerDuty(pdSig(body), body);

    String rotating = "v1=" + WebhookSignatures.hmacHex("old-secret", body) + ", " + pdSig(body);
    WebhookResult repeat = service.handlePagerDuty(rotating, body);

    assertThat(repeat.status()).isEqualTo(200);
    assertThat(repeat.body()).containsEntry("status", "duplicate");
    verify(rcaService, times(1))
        .analyze(
            argThat((RcaRequest r) -> "https://github.com/acme/default.git".equals(r.repoPath())),
            eq("pagerduty"));
  }

  @Test
  void pagerduty_pingBadSignatureOtherEventsAndMalformed() {
    byte[] ping = bytes("{\"event\":{\"event_type\":\"pagey.ping\"}}");
    WebhookResult pong = service.handlePagerDuty(pdSig(ping), ping);
    assertThat(pong.status()).isEqualTo(200);
    assertThat(pong.body()).containsEntry("status", "pong");

    byte[] body = bytes(PagerDutyParserTest.TRIGGERED);
    WebhookResult wrong = service.handlePagerDuty("v1=" + "0".repeat(64), body);
    assertThat(wrong.status()).isEqualTo(401);
    assertThat(wrong.body()).containsEntry("code", "BadSignature");
    assertThat(service.handlePagerDuty(null, body).status()).isEqualTo(401);
    String bare = WebhookSignatures.hmacHex(PD_SECRET, body);
    assertThat(service.handlePagerDuty(bare, body).status()).isEqualTo(401);
    assertThat(count("pagerduty", "bad_signature")).isEqualTo(3);

    byte[] resolved =
        bytes(PagerDutyParserTest.TRIGGERED.replace("incident.triggered", "incident.resolved"));
    WebhookResult ignored = service.handlePagerDuty(pdSig(resolved), resolved);
    assertThat(ignored.status()).isEqualTo(200);
    assertThat(ignored.body()).containsEntry("status", "ignored");

    byte[] bad = bytes("{oops");
    assertThat(service.handlePagerDuty(pdSig(bad), bad).status()).isEqualTo(400);
    verifyNoInteractions(rcaService);
  }

  @Test
  void pagerduty_withoutSecretIsDisabledAndOversizedIsRejected() {
    assertThat(service.rejectOversizedPagerDuty().status()).isEqualTo(413);
    properties.getAlerts().getPagerduty().setSecret("");
    assertThat(service.handlePagerDuty("v1=00", bytes("{}")).status()).isEqualTo(404);
    assertThat(service.rejectOversizedPagerDuty().status()).isEqualTo(404);
  }

  @Test
  void generic_signedAlert_isAnalyzedWithItsOwnRepo() {
    properties.getAlerts().getGeneric().setRepoUrl("https://github.com/acme/default.git");
    byte[] body = bytes(GenericAlertParserTest.FULL);
    String signature = "sha256=" + WebhookSignatures.hmacHex(GENERIC_SECRET, body);

    WebhookResult answer = service.handleGeneric(signature, null, body);

    assertThat(answer.status()).isEqualTo(202);
    assertThat(answer.body()).containsEntry("source", "generic");
    verify(rcaService)
        .analyze(
            argThat(
                (RcaRequest r) ->
                    r.issueDescription().startsWith("Alert 'Checkout p99 latency above 2s'")
                        && r.logContent().contains("HikariPool-1")
                        && r.repoPath().equals("https://github.com/acme/checkout.git")
                        && r.branch().equals("release")),
            eq("generic"));
    verify(slack).notifyResult(any(AlertEvent.class), eq(result));
    assertThat(count("generic", "accepted")).isEqualTo(1);
  }

  @Test
  void generic_bearerTokenWorksAndRepeatsAreSkipped() {
    properties.getAlerts().getGeneric().setRepoUrl("https://github.com/acme/default.git");
    properties.getAlerts().getGeneric().setBranch("prod");
    byte[] body = bytes("{\"id\":\"a-1\",\"title\":\"Disk full\"}");

    assertThat(service.handleGeneric(null, "Bearer " + GENERIC_SECRET, body).status())
        .isEqualTo(202);
    WebhookResult repeat = service.handleGeneric(null, "Bearer " + GENERIC_SECRET, body);

    assertThat(repeat.body()).containsEntry("status", "duplicate");
    verify(rcaService, times(1))
        .analyze(
            argThat(
                (RcaRequest r) ->
                    "https://github.com/acme/default.git".equals(r.repoPath())
                        && "prod".equals(r.branch())),
            eq("generic"));
  }

  @Test
  void generic_badAuthMissingTitleAndMalformed() {
    byte[] body = bytes(GenericAlertParserTest.FULL);
    assertThat(service.handleGeneric("sha256=00", null, body).status()).isEqualTo(401);
    assertThat(service.handleGeneric(null, "Bearer nope", body).status()).isEqualTo(401);
    assertThat(service.handleGeneric(null, null, body).status()).isEqualTo(401);
    assertThat(count("generic", "bad_signature")).isEqualTo(3);

    byte[] noTitle = bytes("{\"description\":\"x\"}");
    WebhookResult missing = service.handleGeneric(null, "Bearer " + GENERIC_SECRET, noTitle);
    assertThat(missing.status()).isEqualTo(400);
    assertThat(missing.body()).containsEntry("code", "MissingTitle");

    byte[] bad = bytes("[1,2]");
    assertThat(service.handleGeneric(null, "Bearer " + GENERIC_SECRET, bad).status())
        .isEqualTo(400);
    verifyNoInteractions(rcaService);
  }

  @Test
  void generic_withoutSecretIsDisabledAndOversizedIsRejected() {
    assertThat(service.rejectOversizedGeneric().status()).isEqualTo(413);
    properties.getAlerts().getGeneric().setSecret(null);
    assertThat(service.handleGeneric(null, "Bearer ", bytes("{}")).status()).isEqualTo(404);
    assertThat(service.rejectOversizedGeneric().status()).isEqualTo(404);
  }

  @Test
  void opsgenie_createdAlert_isAnalyzedAgainstConfiguredRepo() {
    properties.getAlerts().getOpsgenie().setRepoUrl("https://github.com/acme/orders.git");
    properties.getAlerts().getOpsgenie().setBranch("prod");
    byte[] body = bytes(OpsgenieParserTest.CREATED);

    WebhookResult answer = service.handleOpsgenie("Bearer " + OG_TOKEN, body);

    assertThat(answer.status()).isEqualTo(202);
    assertThat(answer.body()).containsEntry("source", "opsgenie");
    verify(rcaService)
        .analyze(
            argThat(
                (RcaRequest r) ->
                    r.issueDescription().startsWith("Opsgenie alert on checkout-api")
                        && r.logContent().contains("[Opsgenie #1791 P1]")
                        && r.logContent().contains("Connection is not available")
                        && r.repoPath().equals("https://github.com/acme/orders.git")
                        && r.branch().equals("prod")),
            eq("opsgenie"));
    verify(slack).notifyResult(any(AlertEvent.class), eq(result));
    assertThat(count("opsgenie", "accepted")).isEqualTo(1);
  }

  @Test
  void opsgenie_repeatIsSkippedAndDefaultRepoIsUsed() {
    properties.getGit().setRepoUrl("https://github.com/acme/default.git");
    byte[] body = bytes(OpsgenieParserTest.CREATED);
    service.handleOpsgenie("Bearer " + OG_TOKEN, body);

    WebhookResult repeat = service.handleOpsgenie("Bearer " + OG_TOKEN, body);

    assertThat(repeat.status()).isEqualTo(200);
    assertThat(repeat.body()).containsEntry("status", "duplicate");
    verify(rcaService, times(1))
        .analyze(
            argThat((RcaRequest r) -> "https://github.com/acme/default.git".equals(r.repoPath())),
            eq("opsgenie"));
  }

  @Test
  void opsgenie_badTokenOtherActionsAndMalformed() {
    byte[] body = bytes(OpsgenieParserTest.CREATED);
    WebhookResult wrong = service.handleOpsgenie("Bearer nope", body);
    assertThat(wrong.status()).isEqualTo(401);
    assertThat(wrong.body()).containsEntry("code", "BadToken");
    assertThat(service.handleOpsgenie(null, body).status()).isEqualTo(401);
    assertThat(service.handleOpsgenie(OG_TOKEN, body).status()).isEqualTo(401);
    assertThat(count("opsgenie", "bad_token")).isEqualTo(3);

    byte[] closed = bytes(OpsgenieParserTest.CREATED.replace("\"Create\"", "\"Close\""));
    WebhookResult ignored = service.handleOpsgenie("Bearer " + OG_TOKEN, closed);
    assertThat(ignored.status()).isEqualTo(200);
    assertThat(ignored.body()).containsEntry("status", "ignored");

    byte[] bad = bytes("{oops");
    assertThat(service.handleOpsgenie("Bearer " + OG_TOKEN, bad).status()).isEqualTo(400);
    verifyNoInteractions(rcaService);
  }

  @Test
  void opsgenie_withoutTokenIsDisabledAndOversizedIsRejected() {
    assertThat(service.rejectOversizedOpsgenie().status()).isEqualTo(413);
    properties.getAlerts().getOpsgenie().setToken("");
    assertThat(service.handleOpsgenie("Bearer ", bytes("{}")).status()).isEqualTo(404);
    assertThat(service.rejectOversizedOpsgenie().status()).isEqualTo(404);
  }

  @Test
  void gitlab_failedPipeline_isAnalyzedAgainstItsProject() {
    byte[] body = bytes(GitLabPipelineParserTest.FAILED);

    WebhookResult answer = service.handleGitLab("Pipeline Hook", GL_TOKEN, body);

    assertThat(answer.status()).isEqualTo(202);
    assertThat(answer.body()).containsEntry("source", "gitlab-ci");
    verify(rcaService)
        .analyze(
            argThat(
                (RcaRequest r) ->
                    r.issueDescription().startsWith("GitLab pipeline #31 failed in acme/shop")
                        && r.logContent().contains("[GitLab job #380] unit-tests stage=test")
                        && r.repoPath().equals("https://gitlab.com/acme/shop.git")
                        && r.branch().equals("main")),
            eq("gitlab-ci"));
    verify(slack).notifyResult(any(AlertEvent.class), eq(result));
    verifyNoInteractions(logFetcher);
    assertThat(count("gitlab-ci", "accepted")).isEqualTo(1);
  }

  @Test
  void gitlab_retryOfTheSamePipelineIsSkipped_andConfiguredRepoWins() {
    properties.getAlerts().getGitlab().setRepoUrl("https://github.com/acme/mirror.git");
    byte[] body = bytes(GitLabPipelineParserTest.FAILED);
    service.handleGitLab("Pipeline Hook", GL_TOKEN, body);

    WebhookResult repeat = service.handleGitLab("Pipeline Hook", GL_TOKEN, body);

    assertThat(repeat.status()).isEqualTo(200);
    assertThat(repeat.body()).containsEntry("status", "duplicate");
    verify(rcaService, times(1))
        .analyze(
            argThat((RcaRequest r) -> "https://github.com/acme/mirror.git".equals(r.repoPath())),
            eq("gitlab-ci"));
  }

  @Test
  void gitlab_badTokenOtherEventsPassedPipelinesAndMalformed() {
    byte[] body = bytes(GitLabPipelineParserTest.FAILED);
    WebhookResult wrong = service.handleGitLab("Pipeline Hook", "nope", body);
    assertThat(wrong.status()).isEqualTo(401);
    assertThat(wrong.body()).containsEntry("code", "BadToken");
    assertThat(service.handleGitLab("Pipeline Hook", null, body).status()).isEqualTo(401);
    assertThat(service.handleGitLab("Pipeline Hook", "Bearer " + GL_TOKEN, body).status())
        .isEqualTo(401);
    assertThat(count("gitlab-ci", "bad_token")).isEqualTo(3);

    WebhookResult push = service.handleGitLab("Push Hook", GL_TOKEN, body);
    assertThat(push.status()).isEqualTo(200);
    assertThat(push.body()).containsEntry("status", "ignored");

    byte[] passed = bytes(GitLabPipelineParserTest.withStatus("success"));
    WebhookResult ignored = service.handleGitLab("Pipeline Hook", GL_TOKEN, passed);
    assertThat(ignored.status()).isEqualTo(200);
    assertThat(ignored.body()).containsEntry("status", "ignored");

    assertThat(service.handleGitLab("Pipeline Hook", GL_TOKEN, bytes("{oops")).status())
        .isEqualTo(400);
    verifyNoInteractions(rcaService);
  }

  @Test
  void gitlab_withoutTokenIsDisabledAndOversizedIsRejected() {
    assertThat(service.rejectOversizedGitLab().status()).isEqualTo(413);
    properties.getAlerts().getGitlab().setToken(" ");
    assertThat(service.handleGitLab("Pipeline Hook", " ", bytes("{}")).status()).isEqualTo(404);
    assertThat(service.rejectOversizedGitLab().status()).isEqualTo(404);
  }

  /** A clock the tests can move forward. */
  private static final class MutableClock extends Clock {
    private Instant now;

    MutableClock(Instant now) {
      this.now = now;
    }

    void advance(Duration by) {
      now = now.plus(by);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
