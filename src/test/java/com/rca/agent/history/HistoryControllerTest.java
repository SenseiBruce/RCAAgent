package com.rca.agent.history;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.rca.agent.model.RcaResponse;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(HistoryController.class)
class HistoryControllerTest {

  @Autowired private MockMvc mockMvc;

  @MockitoBean private AnalysisHistoryService history;

  @Test
  void list_passesFiltersAndReturnsSummaries() throws Exception {
    when(history.search("npe", "HIGH", null, 5))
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
    when(history.search(null, null, null, 20)).thenReturn(List.of());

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

  private static AnalysisRecord record(AnalysisFeedback feedback) {
    return new AnalysisRecord(
        "id-1",
        "api",
        Instant.parse("2026-12-13T08:00:00Z"),
        "NPE on login",
        null,
        null,
        null,
        feedback);
  }

  @Test
  void list_passesFeedbackFilter() throws Exception {
    when(history.search(null, null, "wrong", 20))
        .thenReturn(
            List.of(
                new AnalysisSummary(
                    "id-2",
                    "api",
                    Instant.parse("2026-12-13T08:00:00Z"),
                    "Slow checkout",
                    "LOW",
                    "Index",
                    FeedbackVerdict.WRONG)));

    mockMvc
        .perform(get("/api/v1/rca/analyses").param("feedback", "wrong"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].feedback").value("WRONG"));
  }

  @Test
  void list_unknownFeedbackFilter_isBadRequest() throws Exception {
    when(history.search(null, null, "maybe", 20))
        .thenThrow(new IllegalArgumentException("Unknown feedback filter 'maybe'"));

    mockMvc
        .perform(get("/api/v1/rca/analyses").param("feedback", "maybe"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("IllegalArgument"));
  }

  @Test
  void stats_returnsCounts() throws Exception {
    when(history.feedbackStats()).thenReturn(FeedbackStats.of(5, 2, 1, 1));

    mockMvc
        .perform(get("/api/v1/rca/analyses/stats"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.total").value(5))
        .andExpect(jsonPath("$.reviewed").value(4))
        .andExpect(jsonPath("$.accuracy").value(0.625));
  }

  @Test
  void putFeedback_savesReview() throws Exception {
    AnalysisFeedback feedback =
        new AnalysisFeedback(
            FeedbackVerdict.WRONG, "It was the cache", Instant.parse("2026-12-13T09:00:00Z"));
    when(history.recordFeedback("id-1", FeedbackVerdict.WRONG, "It was the cache"))
        .thenReturn(Optional.of(record(feedback)));

    mockMvc
        .perform(
            put("/api/v1/rca/analyses/id-1/feedback")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"verdict\":\"wrong\",\"note\":\"It was the cache\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.feedback.verdict").value("WRONG"))
        .andExpect(jsonPath("$.feedback.note").value("It was the cache"));
  }

  @Test
  void putFeedback_unknownId_returns404() throws Exception {
    when(history.recordFeedback(eq("missing"), any(), any())).thenReturn(Optional.empty());

    mockMvc
        .perform(
            put("/api/v1/rca/analyses/missing/feedback")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"verdict\":\"CORRECT\"}"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("AnalysisNotFound"));
  }

  @Test
  void putFeedback_missingVerdict_isBadRequest() throws Exception {
    mockMvc
        .perform(
            put("/api/v1/rca/analyses/id-1/feedback")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"note\":\"x\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("ValidationFailed"));
  }

  @Test
  void putFeedback_unknownVerdict_isBadRequest() throws Exception {
    mockMvc
        .perform(
            put("/api/v1/rca/analyses/id-1/feedback")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"verdict\":\"maybe\"}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void putFeedback_noteTooLong_isBadRequest() throws Exception {
    String note = "x".repeat(FeedbackRequest.MAX_NOTE_LENGTH + 1);

    mockMvc
        .perform(
            put("/api/v1/rca/analyses/id-1/feedback")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"verdict\":\"CORRECT\",\"note\":\"" + note + "\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("ValidationFailed"));
  }

  @Test
  void deleteFeedback_removesReview() throws Exception {
    when(history.clearFeedback("id-1")).thenReturn(Optional.of(record(null)));

    mockMvc
        .perform(delete("/api/v1/rca/analyses/id-1/feedback"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.feedback").doesNotExist());
  }

  @Test
  void deleteFeedback_unknownId_returns404() throws Exception {
    when(history.clearFeedback("missing")).thenReturn(Optional.empty());

    mockMvc
        .perform(delete("/api/v1/rca/analyses/missing/feedback"))
        .andExpect(status().isNotFound());
  }

  @Test
  void similar_returnsMatchesWithScores() throws Exception {
    when(history.similarTo("id-1", 3))
        .thenReturn(
            Optional.of(
                List.of(
                    new SimilarAnalysis(
                        "id-2",
                        "api",
                        Instant.parse("2026-12-12T08:00:00Z"),
                        "Orders time out",
                        "HIGH",
                        "Pool too small",
                        FeedbackVerdict.CORRECT,
                        0.41))));

    mockMvc
        .perform(get("/api/v1/rca/analyses/id-1/similar").param("limit", "3"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].id").value("id-2"))
        .andExpect(jsonPath("$[0].score").value(0.41))
        .andExpect(jsonPath("$[0].feedback").value("CORRECT"));
  }

  @Test
  void similar_unknownId_returns404() throws Exception {
    when(history.similarTo("missing", 5)).thenReturn(Optional.empty());

    mockMvc
        .perform(get("/api/v1/rca/analyses/missing/similar"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("AnalysisNotFound"));
  }

  @Test
  void postmortem_returnsMarkdownInline() throws Exception {
    when(history.find("id-1")).thenReturn(Optional.of(record(null)));
    when(history.similarTo("id-1", 3)).thenReturn(Optional.of(List.of()));

    mockMvc
        .perform(get("/api/v1/rca/analyses/id-1/postmortem"))
        .andExpect(status().isOk())
        .andExpect(content().contentTypeCompatibleWith("text/markdown"))
        .andExpect(header().doesNotExist("Content-Disposition"))
        .andExpect(content().string(containsString("# Postmortem: NPE on login")));
  }

  @Test
  void postmortem_download_setsAttachmentFileName() throws Exception {
    when(history.find("id-1")).thenReturn(Optional.of(record(null)));
    when(history.similarTo("id-1", 3)).thenReturn(Optional.empty());

    mockMvc
        .perform(get("/api/v1/rca/analyses/id-1/postmortem").param("download", "true"))
        .andExpect(status().isOk())
        .andExpect(header().string("Content-Disposition", containsString("attachment")))
        .andExpect(header().string("Content-Disposition", containsString("rca-id-1.md")));
  }

  @Test
  void postmortem_unknownId_returns404() throws Exception {
    when(history.find("missing")).thenReturn(Optional.empty());

    mockMvc
        .perform(get("/api/v1/rca/analyses/missing/postmortem"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("AnalysisNotFound"));
  }
}
