package com.rca.agent.history;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.rca.agent.config.RcaProperties;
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

  @MockitoBean private PostmortemIssueService issues;

  @MockitoBean private RcaProperties properties;

  @Test
  void list_passesFiltersAndReturnsSummaries() throws Exception {
    when(history.search(AnalysisFilter.of("npe", "HIGH", null), 5))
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
    when(history.search(AnalysisFilter.of(null, null, null), 20)).thenReturn(List.of());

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
    when(history.search(AnalysisFilter.of(null, null, "wrong"), 20))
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
    when(history.search(AnalysisFilter.of(null, null, "maybe"), 20))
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
  void deleteAnalysis_withToken_returns204() throws Exception {
    deleteToken("s3cret-token");
    when(history.remove("id-1")).thenReturn(true);

    mockMvc
        .perform(delete("/api/v1/rca/analyses/id-1").header("Authorization", "Bearer s3cret-token"))
        .andExpect(status().isNoContent());
    verify(history).remove("id-1");
  }

  @Test
  void deleteAnalysis_withToken_unknownId_returns404() throws Exception {
    deleteToken("s3cret-token");
    when(history.remove("missing")).thenReturn(false);

    mockMvc
        .perform(
            delete("/api/v1/rca/analyses/missing").header("Authorization", "Bearer s3cret-token"))
        .andExpect(status().isNotFound());
  }

  @Test
  void deleteAnalysis_withoutToken_returns401() throws Exception {
    deleteToken("s3cret-token");

    mockMvc
        .perform(delete("/api/v1/rca/analyses/id-1"))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string("WWW-Authenticate", "Bearer"))
        .andExpect(jsonPath("$.code").value("Unauthorized"));
    verify(history, never()).remove(any());
  }

  @Test
  void deleteAnalysis_wrongToken_returns401() throws Exception {
    deleteToken("s3cret-token");

    mockMvc
        .perform(delete("/api/v1/rca/analyses/id-1").header("Authorization", "Bearer guess"))
        .andExpect(status().isUnauthorized());
    mockMvc
        .perform(delete("/api/v1/rca/analyses/id-1").header("Authorization", "s3cret-token"))
        .andExpect(status().isUnauthorized());
    verify(history, never()).remove(any());
  }

  @Test
  void deleteAnalysis_tokenUnset_isDisabled() throws Exception {
    deleteToken(null);

    mockMvc
        .perform(delete("/api/v1/rca/analyses/id-1"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("DeleteDisabled"));
    mockMvc
        .perform(delete("/api/v1/rca/analyses/id-1").header("Authorization", "Bearer "))
        .andExpect(status().isForbidden());
    verify(history, never()).remove(any());
  }

  @Test
  void deleteAnalysis_blankToken_isDisabled() throws Exception {
    deleteToken("   ");

    mockMvc
        .perform(delete("/api/v1/rca/analyses/id-1").header("Authorization", "Bearer    "))
        .andExpect(status().isForbidden());
    verify(history, never()).remove(any());
  }

  private void deleteToken(String token) {
    RcaProperties.HistoryProperties historyProperties = new RcaProperties.HistoryProperties();
    historyProperties.setDeleteToken(token);
    when(properties.getHistory()).thenReturn(historyProperties);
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

  @Test
  void postmortemIssue_newIssue_returns201() throws Exception {
    Instant at = Instant.parse("2026-12-13T09:00:00Z");
    PostmortemIssue issue =
        new PostmortemIssue("acme/shop", 7, "https://github.com/acme/shop/issues/7", at);
    when(issues.open("id-1", "acme/shop", "tok"))
        .thenReturn(Optional.of(new PostmortemIssueService.Outcome(issue, true)));

    mockMvc
        .perform(
            post("/api/v1/rca/analyses/id-1/postmortem/issue")
                .header("X-GitHub-Token", "tok")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"repo\":\"acme/shop\"}"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.number").value(7))
        .andExpect(jsonPath("$.url").value("https://github.com/acme/shop/issues/7"));
  }

  @Test
  void postmortemIssue_existingIssueWithoutBody_returns200() throws Exception {
    PostmortemIssue issue =
        new PostmortemIssue("acme/shop", 7, "https://github.com/acme/shop/issues/7", Instant.now());
    when(issues.open("id-1", null, null))
        .thenReturn(Optional.of(new PostmortemIssueService.Outcome(issue, false)));

    mockMvc
        .perform(post("/api/v1/rca/analyses/id-1/postmortem/issue"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.repo").value("acme/shop"));
  }

  @Test
  void postmortemIssue_errorsMapToStatuses() throws Exception {
    when(issues.open(eq("missing"), any(), any())).thenReturn(Optional.empty());
    mockMvc
        .perform(post("/api/v1/rca/analyses/missing/postmortem/issue"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("AnalysisNotFound"));

    when(issues.open(eq("no-token"), any(), any()))
        .thenThrow(
            new PostmortemIssueException(PostmortemIssueException.Reason.NO_TOKEN, "need a token"));
    mockMvc
        .perform(post("/api/v1/rca/analyses/no-token/postmortem/issue"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("GitHubTokenMissing"));

    when(issues.open(eq("other"), any(), any()))
        .thenThrow(
            new PostmortemIssueException(
                PostmortemIssueException.Reason.REPOSITORY_NOT_ALLOWED, "own token needed"));
    mockMvc
        .perform(post("/api/v1/rca/analyses/other/postmortem/issue"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("RepositoryNotAllowed"));

    when(issues.open(eq("down"), any(), any()))
        .thenThrow(
            new PostmortemIssueException(PostmortemIssueException.Reason.GITHUB_ERROR, "refused"));
    mockMvc
        .perform(post("/api/v1/rca/analyses/down/postmortem/issue"))
        .andExpect(status().isBadGateway())
        .andExpect(jsonPath("$.code").value("GitHubError"));
  }

  @Test
  void postmortemIssue_overlongRepo_isBadRequest() throws Exception {
    mockMvc
        .perform(
            post("/api/v1/rca/analyses/id-1/postmortem/issue")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"repo\":\"" + "a".repeat(301) + "\"}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void trends_passesDaysAndZone() throws Exception {
    IncidentTrends trends =
        new IncidentTrends(
            Instant.parse("2026-12-12T18:30:00Z"),
            Instant.parse("2026-12-13T18:30:00Z"),
            "Asia/Kolkata",
            1,
            2,
            java.util.Map.of("HIGH", 2),
            java.util.Map.of("api", 2),
            List.of(new IncidentTrends.DayCount("2026-12-13", 2, java.util.Map.of("HIGH", 2))),
            List.of(
                new IncidentTrends.HotFile(
                    "Repo.java", 2, Instant.parse("2026-12-13T08:00:00Z"), List.of("a", "b"))),
            List.of());
    when(history.trends(eq(1), eq(java.time.ZoneId.of("Asia/Kolkata")))).thenReturn(trends);

    mockMvc
        .perform(get("/api/v1/rca/analyses/trends").param("days", "1").param("tz", "Asia/Kolkata"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.zone").value("Asia/Kolkata"))
        .andExpect(jsonPath("$.perDay[0].date").value("2026-12-13"))
        .andExpect(jsonPath("$.hotFiles[0].path").value("Repo.java"))
        .andExpect(jsonPath("$.from").value("2026-12-12T18:30:00Z"));
  }

  @Test
  void trends_defaultsToFourteenDaysInUtc() throws Exception {
    when(history.trends(eq(14), eq(java.time.ZoneOffset.UTC)))
        .thenReturn(
            new IncidentTrends(
                Instant.parse("2026-11-30T00:00:00Z"),
                Instant.parse("2026-12-14T00:00:00Z"),
                "Z",
                14,
                0,
                java.util.Map.of(),
                java.util.Map.of(),
                List.of(),
                List.of(),
                List.of()));

    mockMvc
        .perform(get("/api/v1/rca/analyses/trends"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.days").value(14));
  }

  @Test
  void trends_unknownZone_isBadRequest() throws Exception {
    mockMvc
        .perform(get("/api/v1/rca/analyses/trends").param("tz", "Mars/Olympus"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("IllegalArgument"));
  }

  @Test
  void export_returnsCsvDownload() throws Exception {
    AnalysisRecord record =
        new AnalysisRecord(
            "id-1",
            "api",
            Instant.parse("2026-12-18T09:30:00Z"),
            "Login fails, users see 500",
            null,
            null,
            new RcaResponse(
                "Null user",
                "HIGH",
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                Instant.parse("2026-12-18T09:30:00Z")));
    when(history.export(AnalysisFilter.of(null, "HIGH", null), 7, 1000))
        .thenReturn(List.of(record));
    String row = "id-1,2026-12-18T09:30:00Z,api,HIGH,\"Login fails, users see 500\"";

    mockMvc
        .perform(get("/api/v1/rca/analyses/export").param("severity", "HIGH").param("days", "7"))
        .andExpect(status().isOk())
        .andExpect(content().contentTypeCompatibleWith("text/csv"))
        .andExpect(header().string("Content-Disposition", containsString("rca-analyses-")))
        .andExpect(content().string(containsString("id,created_at,source,severity")))
        .andExpect(content().string(containsString(row)));
  }

  @Test
  void export_badDays_isBadRequest() throws Exception {
    when(history.export(AnalysisFilter.of(null, null, null), 0, 1000))
        .thenThrow(new IllegalArgumentException("days must be between 1 and 3650"));

    mockMvc
        .perform(get("/api/v1/rca/analyses/export").param("days", "0"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("IllegalArgument"));
  }

  @Test
  void listAndExport_passSourceRepoAndCommit() throws Exception {
    AnalysisFilter filter =
        new AnalysisFilter(null, null, null, "gitlab-ci", "acme/shop", "1a2b3c4d");
    when(history.search(filter, 20)).thenReturn(List.of());
    when(history.export(filter, null, 1000)).thenReturn(List.of());

    mockMvc
        .perform(
            get("/api/v1/rca/analyses")
                .param("source", "gitlab-ci")
                .param("repo", "acme/shop")
                .param("commit", "1a2b3c4d"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$").isEmpty());
    mockMvc
        .perform(
            get("/api/v1/rca/analyses/export")
                .param("source", "gitlab-ci")
                .param("repo", "acme/shop")
                .param("commit", "1a2b3c4d"))
        .andExpect(status().isOk())
        .andExpect(content().string(containsString("id,created_at,source,severity")));
    verify(history).search(filter, 20);
    verify(history).export(filter, null, 1000);
  }

  @Test
  void list_badCommit_isBadRequest() throws Exception {
    mockMvc
        .perform(get("/api/v1/rca/analyses").param("commit", "not-a-hash"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("IllegalArgument"));
    mockMvc
        .perform(get("/api/v1/rca/analyses/export").param("commit", "abc"))
        .andExpect(status().isBadRequest());
  }
}
