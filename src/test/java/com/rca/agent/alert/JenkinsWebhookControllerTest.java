package com.rca.agent.alert;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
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
class JenkinsWebhookControllerTest {

  @Autowired private MockMvc mockMvc;

  @MockitoBean private AlertService alertService;

  @Test
  void jenkins_passesTokenAndRawBody() throws Exception {
    String body = "{\"build\":{\"phase\":\"FINALIZED\"}}";
    when(alertService.handleJenkins(
            isNull(),
            eq("from-header"),
            eq("from-url"),
            argThat(b -> body.equals(new String(b, UTF_8)))))
        .thenReturn(new WebhookResult(202, Map.of("status", "accepted", "source", "jenkins")));

    mockMvc
        .perform(
            post("/api/v1/rca/webhooks/jenkins?token=from-url")
                .header("X-Jenkins-Token", "from-header")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.source").value("jenkins"));
  }

  @Test
  void jenkins_oversizedBodyIsNotRead() throws Exception {
    when(alertService.rejectOversizedJenkins())
        .thenReturn(new WebhookResult(413, Map.of("code", "PayloadTooLarge", "error", "big")));

    byte[] big = new byte[AlertService.MAX_BODY_BYTES + 1];
    mockMvc
        .perform(
            post("/api/v1/rca/webhooks/jenkins")
                .contentType(MediaType.APPLICATION_JSON)
                .content(big))
        .andExpect(status().isPayloadTooLarge());
  }
}
