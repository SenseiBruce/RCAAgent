package com.rca.agent.status;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(StatusController.class)
class StatusControllerTest {

  @Autowired private MockMvc mockMvc;

  @MockitoBean private SetupStatusService statusService;

  @Test
  void status_isServedAsJson() throws Exception {
    when(statusService.status())
        .thenReturn(
            new SetupStatus(
                false,
                List.of("OPENROUTER_API_KEY is not set, so every analysis fails."),
                List.of(),
                new SetupStatus.Llm("openrouter", "anthropic/claude-3.5-sonnet", false),
                new SetupStatus.History(true, "memory", null, 3, 500),
                new SetupStatus.Alerts(Map.of("github", true, "sentry", false), 0, 0, 20, 2),
                Map.of("slack", false),
                new SetupStatus.Git(true, false),
                false));

    mockMvc
        .perform(get("/api/v1/rca/status"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.ready").value(false))
        .andExpect(jsonPath("$.problems.length()").value(1))
        .andExpect(jsonPath("$.llm.provider").value("openrouter"))
        .andExpect(jsonPath("$.llm.keySet").value(false))
        .andExpect(jsonPath("$.history.entries").value(3))
        .andExpect(jsonPath("$.alerts.webhooks.github").value(true))
        .andExpect(jsonPath("$.notifications.slack").value(false));
  }
}
