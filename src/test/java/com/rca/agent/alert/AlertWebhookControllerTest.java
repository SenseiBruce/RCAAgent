package com.rca.agent.alert;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(AlertWebhookController.class)
class AlertWebhookControllerTest {

  @Autowired private MockMvc mockMvc;

  @MockitoBean private AlertService alertService;

  @Test
  void github_passesHeadersAndRawBody() throws Exception {
    when(alertService.handleGitHub(eq("workflow_run"), eq("sha256=abc"), any()))
        .thenReturn(
            new WebhookResult(202, Map.of("status", "accepted", "source", "github-actions")));

    mockMvc
        .perform(
            post("/api/v1/rca/webhooks/github")
                .header("X-GitHub-Event", "workflow_run")
                .header("X-Hub-Signature-256", "sha256=abc")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"action\":\"completed\"}"))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.status").value("accepted"));
  }

  @Test
  void sentry_mapsResultStatus() throws Exception {
    when(alertService.handleSentry(eq("event_alert"), eq("ff"), any()))
        .thenReturn(new WebhookResult(401, Map.of("code", "BadSignature", "error", "no")));

    mockMvc
        .perform(
            post("/api/v1/rca/webhooks/sentry")
                .header("Sentry-Hook-Resource", "event_alert")
                .header("Sentry-Hook-Signature", "ff")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("BadSignature"));
  }

  @Test
  void missingHeadersAndBody_stillReachService() throws Exception {
    when(alertService.handleGitHub(null, null, null))
        .thenReturn(new WebhookResult(404, Map.of("code", "WebhookDisabled", "error", "off")));

    mockMvc
        .perform(post("/api/v1/rca/webhooks/github"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("WebhookDisabled"));
  }
}
