package com.rca.agent.ratelimit;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Boots the service with a limit of two requests a minute and checks the third is refused. */
@SpringBootTest(properties = {"rca.llm.provider=fake", "rca.rate-limit.requests-per-minute=2"})
@AutoConfigureMockMvc
class RateLimitIntegrationTest {

  @Autowired private MockMvc mockMvc;

  @Test
  void thirdAnalysisInAMinuteIsRefused() throws Exception {
    mockMvc.perform(analyze()).andExpect(status().isOk());
    mockMvc
        .perform(analyze())
        .andExpect(status().isOk())
        .andExpect(header().string("X-RateLimit-Remaining", "0"));

    mockMvc
        .perform(analyze())
        .andExpect(status().isTooManyRequests())
        .andExpect(header().exists("Retry-After"))
        .andExpect(jsonPath("$.code").value("RateLimited"));

    mockMvc.perform(get("/api/v1/rca/health")).andExpect(status().isOk());
  }

  private static MockHttpServletRequestBuilder analyze() {
    return post("/api/v1/rca/analyze")
        .contentType(MediaType.APPLICATION_JSON)
        .content("{\"issueDescription\":\"Checkout returns 500\"}");
  }
}
