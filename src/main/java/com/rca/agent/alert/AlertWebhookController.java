package com.rca.agent.alert;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Alert webhooks that start an analysis.
 *
 * <ul>
 *   <li>{@code POST /api/v1/rca/webhooks/github} — GitHub {@code workflow_run} events; failed runs
 *       are analyzed. Signed with {@code GITHUB_WEBHOOK_SECRET}.
 *   <li>{@code POST /api/v1/rca/webhooks/sentry} — Sentry alert rules and new issues. Signed with
 *       {@code SENTRY_WEBHOOK_SECRET}.
 * </ul>
 *
 * <p>Both answer 202 once the analysis is queued; the result is saved to history and posted to
 * Slack when {@code SLACK_WEBHOOK_URL} is set.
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
      @RequestBody(required = false) byte[] body) {
    return toResponse(alertService.handleGitHub(event, signature, body));
  }

  @PostMapping("/sentry")
  public ResponseEntity<Map<String, String>> sentry(
      @RequestHeader(value = "Sentry-Hook-Resource", required = false) String resource,
      @RequestHeader(value = "Sentry-Hook-Signature", required = false) String signature,
      @RequestBody(required = false) byte[] body) {
    return toResponse(alertService.handleSentry(resource, signature, body));
  }

  private static ResponseEntity<Map<String, String>> toResponse(WebhookResult result) {
    return ResponseEntity.status(result.status()).body(result.body());
  }
}
