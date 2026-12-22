package com.rca.agent.alert;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.HttpServletRequest;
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
    when(alertService.handleGitHub(
            eq("workflow_run"),
            eq("sha256=abc"),
            argThat(b -> "{\"action\":\"completed\"}".equals(new String(b, UTF_8)))))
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
  void alertmanager_passesAuthorizationAndBody() throws Exception {
    when(alertService.handleAlertmanager(
            eq("Bearer t"), argThat(b -> "{\"status\":\"firing\"}".equals(new String(b, UTF_8)))))
        .thenReturn(new WebhookResult(202, Map.of("status", "accepted", "source", "alertmanager")));

    mockMvc
        .perform(
            post("/api/v1/rca/webhooks/alertmanager")
                .header("Authorization", "Bearer t")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"firing\"}"))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.source").value("alertmanager"));
  }

  @Test
  void gitlab_passesEventTokenAndBody() throws Exception {
    when(alertService.handleGitLab(
            eq("Pipeline Hook"),
            eq("t"),
            argThat(b -> "{\"object_kind\":\"pipeline\"}".equals(new String(b, UTF_8)))))
        .thenReturn(new WebhookResult(202, Map.of("status", "accepted", "source", "gitlab-ci")));

    mockMvc
        .perform(
            post("/api/v1/rca/webhooks/gitlab")
                .header("X-Gitlab-Event", "Pipeline Hook")
                .header("X-Gitlab-Token", "t")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"object_kind\":\"pipeline\"}"))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.source").value("gitlab-ci"));
  }

  @Test
  void opsgenie_passesAuthorizationAndBody() throws Exception {
    when(alertService.handleOpsgenie(
            eq("Bearer t"), argThat(b -> "{\"action\":\"Create\"}".equals(new String(b, UTF_8)))))
        .thenReturn(new WebhookResult(202, Map.of("status", "accepted", "source", "opsgenie")));

    mockMvc
        .perform(
            post("/api/v1/rca/webhooks/opsgenie")
                .header("Authorization", "Bearer t")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"action\":\"Create\"}"))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.source").value("opsgenie"));
  }

  @Test
  void pagerduty_passesSignatureAndBody() throws Exception {
    when(alertService.handlePagerDuty(
            eq("v1=abc"), argThat(b -> "{\"event\":{}}".equals(new String(b, UTF_8)))))
        .thenReturn(new WebhookResult(202, Map.of("status", "accepted", "source", "pagerduty")));

    mockMvc
        .perform(
            post("/api/v1/rca/webhooks/pagerduty")
                .header("X-PagerDuty-Signature", "v1=abc")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"event\":{}}"))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.source").value("pagerduty"));
  }

  @Test
  void generic_passesBothAuthHeadersAndBody() throws Exception {
    when(alertService.handleGeneric(
            eq("sha256=ab"),
            eq("Bearer s"),
            argThat(b -> "{\"title\":\"t\"}".equals(new String(b, UTF_8)))))
        .thenReturn(new WebhookResult(202, Map.of("status", "accepted", "source", "generic")));

    mockMvc
        .perform(
            post("/api/v1/rca/webhooks/generic")
                .header("X-RCA-Signature", "sha256=ab")
                .header("Authorization", "Bearer s")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"t\"}"))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.source").value("generic"));
  }

  @Test
  void missingHeadersAndBody_stillReachService() throws Exception {
    when(alertService.handleGitHub(isNull(), isNull(), argThat(b -> b != null && b.length == 0)))
        .thenReturn(new WebhookResult(404, Map.of("code", "WebhookDisabled", "error", "off")));

    mockMvc
        .perform(post("/api/v1/rca/webhooks/github"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("WebhookDisabled"));
  }

  @Test
  void bodyOverLimit_isRejectedWithoutReachingHandler() throws Exception {
    when(alertService.rejectOversizedSentry())
        .thenReturn(new WebhookResult(413, Map.of("code", "PayloadTooLarge", "error", "big")));

    mockMvc
        .perform(
            post("/api/v1/rca/webhooks/sentry")
                .contentType(MediaType.APPLICATION_JSON)
                .content(new byte[AlertService.MAX_BODY_BYTES + 1]))
        .andExpect(status().isPayloadTooLarge())
        .andExpect(jsonPath("$.code").value("PayloadTooLarge"));
    verify(alertService, never()).handleSentry(any(), any(), any());
  }

  @Test
  void readBounded_trustsDeclaredLengthAndStopsAtLimit() throws Exception {
    HttpServletRequest declaredTooBig = org.mockito.Mockito.mock(HttpServletRequest.class);
    when(declaredTooBig.getContentLengthLong()).thenReturn(AlertService.MAX_BODY_BYTES + 1L);
    assertThat(AlertWebhookController.readBounded(declaredTooBig)).isNull();
    verify(declaredTooBig, never()).getInputStream();

    org.springframework.mock.web.MockHttpServletRequest ok =
        new org.springframework.mock.web.MockHttpServletRequest();
    ok.setContent("{}".getBytes(UTF_8));
    assertThat(AlertWebhookController.readBounded(ok)).isEqualTo("{}".getBytes(UTF_8));
  }
}
