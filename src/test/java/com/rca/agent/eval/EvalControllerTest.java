package com.rca.agent.eval;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(EvalController.class)
class EvalControllerTest {

  @Autowired private MockMvc mockMvc;

  @MockitoBean private EvalService evalService;

  private static final EvalReport REPORT =
      new EvalReport(
          "fake",
          Instant.parse("2026-12-13T12:00:00Z"),
          0.7,
          1,
          1,
          0.9,
          List.of(
              new EvalCaseResult(
                  "db-pool",
                  "Pool",
                  true,
                  0.9,
                  true,
                  List.of("pool"),
                  List.of(),
                  "HIGH",
                  "pool",
                  null,
                  10)));

  @Test
  void cases_listsIdsAndSeverities() throws Exception {
    when(evalService.isEnabled()).thenReturn(true);
    when(evalService.cases())
        .thenReturn(
            List.of(
                new EvalCase(
                    "db-pool",
                    "Pool exhausted",
                    "d",
                    "secret logs",
                    new EvalCase.Expectation(List.of("HIGH"), List.of("pool"), 1))));

    mockMvc
        .perform(get("/api/v1/rca/eval/cases"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].id").value("db-pool"))
        .andExpect(jsonPath("$[0].expectedSeverities[0]").value("HIGH"))
        .andExpect(jsonPath("$[0].logContent").doesNotExist());
  }

  @Test
  void cases_whenDisabled_returns404() throws Exception {
    when(evalService.isEnabled()).thenReturn(false);

    mockMvc
        .perform(get("/api/v1/rca/eval/cases"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("EvalDisabled"));
  }

  @Test
  void run_withoutBody_runsAll() throws Exception {
    when(evalService.run(null)).thenReturn(REPORT);

    mockMvc
        .perform(post("/api/v1/rca/eval/runs"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.passed").value(1))
        .andExpect(jsonPath("$.results[0].id").value("db-pool"));
  }

  @Test
  void run_withCaseIds_passesThem() throws Exception {
    when(evalService.run(any())).thenReturn(REPORT);

    mockMvc
        .perform(
            post("/api/v1/rca/eval/runs")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"caseIds\":[\"db-pool\"]}"))
        .andExpect(status().isOk());
    verify(evalService).run(List.of("db-pool"));
  }

  @Test
  void run_unknownCase_returns400() throws Exception {
    when(evalService.run(any())).thenThrow(new UnknownEvalCaseException(List.of("zzz")));

    mockMvc
        .perform(
            post("/api/v1/rca/eval/runs")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"caseIds\":[\"zzz\"]}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("UnknownEvalCase"));
  }

  @Test
  void run_whenDisabled_returns404() throws Exception {
    when(evalService.run(any())).thenThrow(new EvalDisabledException());

    mockMvc.perform(post("/api/v1/rca/eval/runs")).andExpect(status().isNotFound());
  }

  @Test
  void run_whileAnotherRunIsInProgress_returns409() throws Exception {
    when(evalService.run(any())).thenThrow(new EvalRunningException());

    mockMvc
        .perform(post("/api/v1/rca/eval/runs"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("EvalRunning"));
  }
}
