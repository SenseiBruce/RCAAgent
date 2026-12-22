package com.rca.agent.alert;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(DigestController.class)
class DigestControllerTest {

  @Autowired private MockMvc mockMvc;

  @MockitoBean private SlackDigest digest;

  @Test
  void digest_defaultsToSevenDaysInTheDigestZone() throws Exception {
    when(digest.zone()).thenReturn(ZoneOffset.UTC);
    when(digest.render(7, ZoneOffset.UTC)).thenReturn("*Incident digest*");

    mockMvc
        .perform(get("/api/v1/rca/analyses/digest"))
        .andExpect(status().isOk())
        .andExpect(content().contentTypeCompatibleWith("text/plain"))
        .andExpect(content().string("*Incident digest*"));
  }

  @Test
  void digest_passesDaysAndZone() throws Exception {
    when(digest.render(14, ZoneId.of("Asia/Kolkata"))).thenReturn("two weeks");

    mockMvc
        .perform(get("/api/v1/rca/analyses/digest").param("days", "14").param("tz", "Asia/Kolkata"))
        .andExpect(status().isOk())
        .andExpect(content().string("two weeks"));
  }

  @Test
  void digest_unknownZone_returns400() throws Exception {
    mockMvc
        .perform(get("/api/v1/rca/analyses/digest").param("tz", "Mars/Olympus"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void digest_teamsFormat_returnsTheCardAsJson() throws Exception {
    when(digest.zone()).thenReturn(ZoneOffset.UTC);
    when(digest.renderTeams(7, ZoneOffset.UTC)).thenReturn("{\"type\":\"AdaptiveCard\"}");

    mockMvc
        .perform(get("/api/v1/rca/analyses/digest").param("format", "teams"))
        .andExpect(status().isOk())
        .andExpect(content().contentTypeCompatibleWith("application/json"))
        .andExpect(content().json("{\"type\":\"AdaptiveCard\"}"));
  }

  @Test
  void digest_unknownFormat_returns400() throws Exception {
    when(digest.zone()).thenReturn(ZoneOffset.UTC);

    mockMvc
        .perform(get("/api/v1/rca/analyses/digest").param("format", "xml"))
        .andExpect(status().isBadRequest());
  }
}
