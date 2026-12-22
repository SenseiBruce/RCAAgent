package com.rca.agent.alert;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.mockito.ArgumentMatchers.argThat;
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
class CircleCiWebhookControllerTest {

  @Autowired private MockMvc mockMvc;

  @MockitoBean private AlertService alertService;

  @Test
  void circleci_passesHeadersAndRawBody() throws Exception {
    String body = "{\"type\":\"workflow-completed\"}";
    when(alertService.handleCircleCi(
            eq("workflow-completed"),
            eq("v1=abc"),
            argThat(b -> body.equals(new String(b, UTF_8)))))
        .thenReturn(new WebhookResult(202, Map.of("status", "accepted", "source", "circleci")));

    mockMvc
        .perform(
            post("/api/v1/rca/webhooks/circleci")
                .header("circleci-event-type", "workflow-completed")
                .header("circleci-signature", "v1=abc")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.source").value("circleci"));
  }

  @Test
  void circleci_oversizedBodyIsNotRead() throws Exception {
    when(alertService.rejectOversizedCircleCi())
        .thenReturn(new WebhookResult(413, Map.of("code", "PayloadTooLarge", "error", "big")));

    byte[] big = new byte[AlertService.MAX_BODY_BYTES + 1];
    mockMvc
        .perform(
            post("/api/v1/rca/webhooks/circleci")
                .contentType(MediaType.APPLICATION_JSON)
                .content(big))
        .andExpect(status().isPayloadTooLarge());
  }
}
