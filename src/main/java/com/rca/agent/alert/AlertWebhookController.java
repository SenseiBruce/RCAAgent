package com.rca.agent.alert;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Alert webhooks that start an analysis.
 *
 * <ul>
 *   <li>{@code POST /api/v1/rca/webhooks/github} — GitHub {@code workflow_run} events; failed runs
 *       are analyzed. Signed with {@code GITHUB_WEBHOOK_SECRET}.
 *   <li>{@code POST /api/v1/rca/webhooks/sentry} — Sentry alert rules and new issues. Signed with
 *       {@code SENTRY_WEBHOOK_SECRET}.
 *   <li>{@code POST /api/v1/rca/webhooks/circleci} — CircleCI {@code workflow-completed} events;
 *       failed and errored workflows are analyzed. Signed with {@code CIRCLECI_WEBHOOK_SECRET}.
 *   <li>{@code POST /api/v1/rca/webhooks/alertmanager} — Prometheus Alertmanager; firing alert
 *       groups are analyzed. Authorized with the bearer token {@code ALERTMANAGER_WEBHOOK_TOKEN}.
 *   <li>{@code POST /api/v1/rca/webhooks/pagerduty} — PagerDuty v3 webhooks; triggered and reopened
 *       incidents are analyzed. Signed with {@code PAGERDUTY_WEBHOOK_SECRET}.
 *   <li>{@code POST /api/v1/rca/webhooks/gitlab} — GitLab pipeline events; failed pipelines are
 *       analyzed. Authorized with {@code GITLAB_WEBHOOK_TOKEN}, sent as {@code X-Gitlab-Token}.
 *   <li>{@code POST /api/v1/rca/webhooks/generic} — a plain JSON alert from any tool that can send
 *       one. Signed with, or authorized by the bearer token, {@code GENERIC_WEBHOOK_SECRET}.
 *   <li>{@code POST /api/v1/rca/webhooks/opsgenie} — Opsgenie webhook integrations; newly created
 *       alerts are analyzed. Authorized with the bearer token {@code OPSGENIE_WEBHOOK_TOKEN}.
 *   <li>{@code POST /api/v1/rca/webhooks/jenkins} — Jenkins Notification plugin; failed and
 *       unstable builds are analyzed. Authorized with {@code JENKINS_WEBHOOK_TOKEN}, sent as {@code
 *       ?token=}, a bearer token or {@code X-Jenkins-Token}.
 * </ul>
 *
 * <p>Each answers 202 once the analysis is queued; the result is saved to history and posted to
 * Slack when {@code SLACK_WEBHOOK_URL} is set, and to Microsoft Teams when {@code
 * TEAMS_WEBHOOK_URL} is set.
 */
@RestController
@RequestMapping("/api/v1/rca/webhooks")
public class AlertWebhookController {

  private final AlertService alertService;

  public AlertWebhookController(AlertService alertService) {
    this.alertService = alertService;
  }

  @PostMapping("/github")
  public ResponseEntity<Map<String, String>> github(
      @RequestHeader(value = "X-GitHub-Event", required = false) String event,
      @RequestHeader(value = "X-Hub-Signature-256", required = false) String signature,
      HttpServletRequest request)
      throws IOException {
    byte[] body = readBounded(request);
    if (body == null) return toResponse(alertService.rejectOversizedGitHub());
    return toResponse(alertService.handleGitHub(event, signature, body));
  }

  @PostMapping("/sentry")
  public ResponseEntity<Map<String, String>> sentry(
      @RequestHeader(value = "Sentry-Hook-Resource", required = false) String resource,
      @RequestHeader(value = "Sentry-Hook-Signature", required = false) String signature,
      HttpServletRequest request)
      throws IOException {
    byte[] body = readBounded(request);
    if (body == null) return toResponse(alertService.rejectOversizedSentry());
    return toResponse(alertService.handleSentry(resource, signature, body));
  }

  @PostMapping("/circleci")
  public ResponseEntity<Map<String, String>> circleci(
      @RequestHeader(value = "circleci-event-type", required = false) String event,
      @RequestHeader(value = "circleci-signature", required = false) String signature,
      HttpServletRequest request)
      throws IOException {
    byte[] body = readBounded(request);
    if (body == null) return toResponse(alertService.rejectOversizedCircleCi());
    return toResponse(alertService.handleCircleCi(event, signature, body));
  }

  @PostMapping("/alertmanager")
  public ResponseEntity<Map<String, String>> alertmanager(
      @RequestHeader(value = "Authorization", required = false) String authorization,
      HttpServletRequest request)
      throws IOException {
    byte[] body = readBounded(request);
    if (body == null) return toResponse(alertService.rejectOversizedAlertmanager());
    return toResponse(alertService.handleAlertmanager(authorization, body));
  }

  @PostMapping("/pagerduty")
  public ResponseEntity<Map<String, String>> pagerduty(
      @RequestHeader(value = "X-PagerDuty-Signature", required = false) String signature,
      HttpServletRequest request)
      throws IOException {
    byte[] body = readBounded(request);
    if (body == null) return toResponse(alertService.rejectOversizedPagerDuty());
    return toResponse(alertService.handlePagerDuty(signature, body));
  }

  @PostMapping("/gitlab")
  public ResponseEntity<Map<String, String>> gitlab(
      @RequestHeader(value = "X-Gitlab-Event", required = false) String event,
      @RequestHeader(value = "X-Gitlab-Token", required = false) String token,
      HttpServletRequest request)
      throws IOException {
    byte[] body = readBounded(request);
    if (body == null) return toResponse(alertService.rejectOversizedGitLab());
    return toResponse(alertService.handleGitLab(event, token, body));
  }

  @PostMapping("/generic")
  public ResponseEntity<Map<String, String>> generic(
      @RequestHeader(value = "X-RCA-Signature", required = false) String signature,
      @RequestHeader(value = "Authorization", required = false) String authorization,
      HttpServletRequest request)
      throws IOException {
    byte[] body = readBounded(request);
    if (body == null) return toResponse(alertService.rejectOversizedGeneric());
    return toResponse(alertService.handleGeneric(signature, authorization, body));
  }

  @PostMapping("/opsgenie")
  public ResponseEntity<Map<String, String>> opsgenie(
      @RequestHeader(value = "Authorization", required = false) String authorization,
      HttpServletRequest request)
      throws IOException {
    byte[] body = readBounded(request);
    if (body == null) return toResponse(alertService.rejectOversizedOpsgenie());
    return toResponse(alertService.handleOpsgenie(authorization, body));
  }

  @PostMapping("/jenkins")
  public ResponseEntity<Map<String, String>> jenkins(
      @RequestHeader(value = "Authorization", required = false) String authorization,
      @RequestHeader(value = "X-Jenkins-Token", required = false) String tokenHeader,
      @RequestParam(value = "token", required = false) String tokenParam,
      HttpServletRequest request)
      throws IOException {
    byte[] body = readBounded(request);
    if (body == null) return toResponse(alertService.rejectOversizedJenkins());
    return toResponse(alertService.handleJenkins(authorization, tokenHeader, tokenParam, body));
  }

  /**
   * Reads the body, stopping as soon as it passes {@link AlertService#MAX_BODY_BYTES}, so an
   * unsigned caller can't make the server buffer a huge request before the size check.
   *
   * @return the body, or {@code null} when it is too large
   */
  static byte[] readBounded(HttpServletRequest request) throws IOException {
    long declared = request.getContentLengthLong();
    if (declared > AlertService.MAX_BODY_BYTES) return null;
    try (InputStream in = request.getInputStream()) {
      byte[] body = in.readNBytes(AlertService.MAX_BODY_BYTES + 1);
      return body.length > AlertService.MAX_BODY_BYTES ? null : body;
    }
  }

  private static ResponseEntity<Map<String, String>> toResponse(WebhookResult result) {
    return ResponseEntity.status(result.status()).body(result.body());
  }
}
