package com.rca.agent.alert;

import java.util.Map;

/**
 * What a webhook call should answer.
 *
 * @param status HTTP status code
 * @param body JSON body
 */
public record WebhookResult(int status, Map<String, String> body) {

  static WebhookResult accepted(String source) {
    return new WebhookResult(202, Map.of("status", "accepted", "source", source));
  }

  static WebhookResult ignored(String reason) {
    return new WebhookResult(200, Map.of("status", "ignored", "reason", reason));
  }

  static WebhookResult error(int status, String code, String message) {
    return new WebhookResult(status, Map.of("code", code, "error", message));
  }
}
