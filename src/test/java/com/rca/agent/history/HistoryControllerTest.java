package com.rca.agent.history;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.rca.agent.model.RcaResponse;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(HistoryController.class)
class HistoryControllerTest {

  @Autowired private MockMvc mockMvc;

  @MockitoBean private AnalysisHistoryService history;

  @Test
  void list_passesFiltersAndReturnsSummaries() throws Exception {
    when(history.search("npe", "HIGH", 5))
        .thenReturn(
            List.of(
                new AnalysisSummary(
                    "id-1",
                    "api",
                    Instant.parse("2026-12-13T08:00:00Z"),
                    "NPE on login",
                    "HIGH",
                    "Null user")));

    mockMvc
        .perform(
            get("/api/v1/rca/analyses")
                .param("q", "npe")
                .param("severity", "HIGH")
                .param("limit", "5"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].id").value("id-1"))
        .andExpect(jsonPath("$[0].issueDescription").value("NPE on login"))
        .andExpect(jsonPath("$[0].severity").value("HIGH"));
  }

  @Test
  void list_defaultsToTwenty() throws Exception {
    when(history.search(null, null, 20)).thenReturn(List.of());

    mockMvc
        .perform(get("/api/v1/rca/analyses"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$").isEmpty());
  }

  @Test
  void list_nonNumericLimit_isBadRequest() throws Exception {
    mockMvc
        .perform(get("/api/v1/rca/analyses").param("limit", "abc"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("InvalidParameter"));
  }

  @Test
  void get_knownId_returnsRecord() throws Exception {
    RcaResponse result =
        new RcaResponse(
                "Null user",
                "HIGH",
                List.of("NPE"),
                List.of(),
                List.of(),
                List.of("Add a null check"),
                Instant.parse("2026-12-13T08:00:00Z"))
            .withAnalysisId("id-1");
    when(history.find("id-1"))
        .thenReturn(
            Optional.of(
                new AnalysisRecord(
                    "id-1",
                    "chat",
                    Instant.parse("2026-12-13T08:00:00Z"),
                    "NPE on login",
                    "/repo",
                    "main",
                    result)));

    mockMvc
        .perform(get("/api/v1/rca/analyses/id-1"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.source").value("chat"))
        .andExpect(jsonPath("$.result.rootCause").value("Null user"))
        .andExpect(jsonPath("$.result.analysisId").value("id-1"));
  }

  @Test
  void get_unknownId_returns404() throws Exception {
    when(history.find("missing")).thenReturn(Optional.empty());

    mockMvc
        .perform(get("/api/v1/rca/analyses/missing"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("AnalysisNotFound"));
  }
}
