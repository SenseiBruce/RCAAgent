package com.rca.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.rca.agent.analyzer.code.CodeContextService;
import com.rca.agent.analyzer.code.FileReference;
import com.rca.agent.analyzer.git.GitAnalyzerService;
import com.rca.agent.analyzer.git.RepoResolver;
import com.rca.agent.analyzer.git.RepoResolver.ResolvedRepo;
import com.rca.agent.analyzer.log.LogAnalyzerService;
import com.rca.agent.analyzer.log.LogEntry;
import com.rca.agent.config.RcaProperties.HistoryProperties;
import com.rca.agent.history.AnalysisHistoryService;
import com.rca.agent.history.FeedbackVerdict;
import com.rca.agent.llm.LlmProvider;
import com.rca.agent.model.RcaRequest;
import com.rca.agent.model.RcaResponse;
import com.rca.agent.model.RcaResponse.GitChange;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class RcaServiceTest {

  @Mock private LogAnalyzerService logAnalyzer;

  @Mock private GitAnalyzerService gitAnalyzer;

  @Mock private CodeContextService codeContext;

  @Mock private RepoResolver repoResolver;

  @Mock private PromptService promptService;

  @Mock private LlmProvider llmProvider;

  private RcaService rcaService;

  private AnalysisHistoryService history;

  @BeforeEach
  void setUp() {
    history = new AnalysisHistoryService(new HistoryProperties(), Clock.systemUTC());
    rcaService =
        new RcaService(
            logAnalyzer,
            gitAnalyzer,
            codeContext,
            repoResolver,
            promptService,
            llmProvider,
            history,
            new SimpleMeterRegistry());
    lenient().when(promptService.renderRcaPrompt(any())).thenReturn("rendered prompt");
    lenient().when(logAnalyzer.redactForLlm(any())).thenAnswer(i -> i.getArgument(0));
  }

  @Test
  @SuppressWarnings("unchecked")
  void analyze_promptGetsTheMaskedIssueDescription() {
    RcaRequest request =
        new RcaRequest("Login fails, password=hunter2", null, null, null, null, null);
    when(logAnalyzer.redactForLlm("Login fails, password=hunter2"))
        .thenReturn("Login fails, password=[REDACTED:secret]");
    when(llmProvider.analyze(anyString())).thenReturn("{\"rootCause\":\"x\",\"severity\":\"LOW\"}");
    when(llmProvider.name()).thenReturn("test");

    rcaService.analyzeWithoutSaving(request);

    ArgumentCaptor<Map<String, String>> vars = ArgumentCaptor.forClass(Map.class);
    verify(promptService).renderRcaPrompt(vars.capture());
    assertThat(vars.getValue().get("issueDescription"))
        .isEqualTo("Login fails, password=[REDACTED:secret]");
  }

  @Test
  void analyze_withLogContent_callsLogAnalyzer() {
    RcaRequest request =
        new RcaRequest("NPE on login", null, "2024-01-15T10:30:00Z ERROR NPE", null, null, null);
    List<LogEntry> entries =
        List.of(new LogEntry(Instant.now(), "ERROR", "NPE", "", java.util.Map.of()));

    when(logAnalyzer.analyze(anyString())).thenReturn(entries);
    when(logAnalyzer.summarizeForLlm(any())).thenReturn("LOG SUMMARY");
    when(llmProvider.analyze(anyString()))
        .thenReturn(
            "{\"rootCause\":\"null pointer\",\"severity\":\"HIGH\",\"evidenceFromLogs\":[\"NPE\"],\"recommendations\":[\"add null check\"]}");
    when(llmProvider.name()).thenReturn("test");

    RcaResponse response = rcaService.analyze(request);

    assertThat(response.rootCause()).isEqualTo("null pointer");
    assertThat(response.severity()).isEqualTo("HIGH");
    verify(logAnalyzer).analyze("2024-01-15T10:30:00Z ERROR NPE");
  }

  @Test
  void analyzeWithoutSaving_leavesHistoryEmpty() {
    RcaRequest request = new RcaRequest("Checkout slow", null, null, null, null, null);
    when(llmProvider.analyze(anyString()))
        .thenReturn("{\"rootCause\":\"missing index\",\"severity\":\"LOW\"}");
    when(llmProvider.name()).thenReturn("test");

    RcaResponse response = rcaService.analyzeWithoutSaving(request);

    assertThat(response.rootCause()).isEqualTo("missing index");
    assertThat(response.analysisId()).isNull();
    assertThat(history.search(null, null, 10)).isEmpty();
  }

  @Test
  void analyze_savesResultToHistoryWithSource() {
    RcaRequest request = new RcaRequest("Checkout slow", null, null, null, null, null);
    when(llmProvider.analyze(anyString()))
        .thenReturn("{\"rootCause\":\"missing index\",\"severity\":\"LOW\"}");
    when(llmProvider.name()).thenReturn("test");

    RcaResponse viaApi = rcaService.analyze(request);
    RcaResponse viaChat = rcaService.analyze(request, "chat");

    assertThat(viaApi.analysisId()).isNotBlank();
    assertThat(history.find(viaApi.analysisId()).orElseThrow().source()).isEqualTo("api");
    assertThat(history.find(viaChat.analysisId()).orElseThrow().source()).isEqualTo("chat");
    assertThat(history.find(viaChat.analysisId()).orElseThrow().result().rootCause())
        .isEqualTo("missing index");
  }

  @Test
  void analyze_failure_isNotSaved() {
    RcaRequest request = new RcaRequest("issue", null, null, null, null, null);
    when(llmProvider.analyze(anyString())).thenThrow(new IllegalStateException("LLM down"));

    assertThatThrownBy(() -> rcaService.analyze(request)).isInstanceOf(IllegalStateException.class);
    assertThat(history.size()).isZero();
  }

  @Test
  void analyze_withLogFilePath_callsAnalyzeFromFile() throws Exception {
    RcaRequest request = new RcaRequest("issue", "/path/to/log", null, null, null, null);
    List<LogEntry> entries =
        List.of(new LogEntry(Instant.now(), "ERROR", "error", "", java.util.Map.of()));

    when(logAnalyzer.analyzeFromFile("/path/to/log")).thenReturn(entries);
    when(logAnalyzer.summarizeForLlm(any())).thenReturn("LOG SUMMARY");
    when(llmProvider.analyze(anyString()))
        .thenReturn(
            "{\"rootCause\":\"file error\",\"severity\":\"MEDIUM\",\"evidenceFromLogs\":[],\"recommendations\":[]}");
    when(llmProvider.name()).thenReturn("test");

    RcaResponse response = rcaService.analyze(request);

    assertThat(response.rootCause()).isEqualTo("file error");
    verify(logAnalyzer).analyzeFromFile("/path/to/log");
  }

  @Test
  void analyze_noLogData_skipsLogAnalysis() {
    RcaRequest request = new RcaRequest("issue", null, null, null, null, null);

    when(llmProvider.analyze(anyString()))
        .thenReturn(
            "{\"rootCause\":\"unknown\",\"severity\":\"LOW\",\"evidenceFromLogs\":[],\"recommendations\":[]}");
    when(llmProvider.name()).thenReturn("test");

    RcaResponse response = rcaService.analyze(request);

    assertThat(response.rootCause()).isEqualTo("unknown");
    verify(logAnalyzer, never()).analyze(anyString());
  }

  @Test
  void analyze_withRepoPath_callsGitAnalyzer() throws Exception {
    RcaRequest request = new RcaRequest("issue", null, "ERROR log", "/repo", "main", null);
    List<LogEntry> entries =
        List.of(new LogEntry(Instant.now(), "ERROR", "err", "", java.util.Map.of()));
    List<GitChange> commits =
        List.of(new GitChange("abc123", "dev", "fix", Instant.now(), List.of("App.java")));

    when(repoResolver.resolve("/repo", "main")).thenReturn(new ResolvedRepo("/repo", false));
    when(logAnalyzer.analyze(anyString())).thenReturn(entries);
    when(logAnalyzer.summarizeForLlm(any())).thenReturn("LOG");
    when(gitAnalyzer.getRecentCommits(eq("/repo"), eq("main"), any())).thenReturn(commits);
    when(gitAnalyzer.summarizeForLlm(commits)).thenReturn("GIT SUMMARY");
    when(llmProvider.analyze(anyString()))
        .thenReturn(
            "{\"rootCause\":\"bug\",\"severity\":\"HIGH\",\"evidenceFromLogs\":[],\"recommendations\":[]}");
    when(llmProvider.name()).thenReturn("test");

    RcaResponse response = rcaService.analyze(request);

    assertThat(response.relatedCommits()).hasSize(1);
    verify(gitAnalyzer, times(2)).getRecentCommits(eq("/repo"), eq("main"), any());
  }

  @Test
  void analyze_findsSuspectCommitsFromBlameOfTheErrorLines() throws Exception {
    RcaRequest request = new RcaRequest("issue", null, "ERROR log", "/repo", "main", null);
    List<LogEntry> entries =
        List.of(new LogEntry(Instant.now(), "ERROR", "err", "", java.util.Map.of()));
    String path = "src/main/java/com/acme/UserService.java";
    List<GitChange> commits =
        List.of(
            new GitChange("aaaa1111", "ann", "docs", Instant.now(), List.of("README.md")),
            new GitChange("bbbb2222", "bo", "cache users", Instant.now(), List.of(path)));

    when(repoResolver.resolve("/repo", "main")).thenReturn(new ResolvedRepo("/repo", false));
    when(logAnalyzer.analyze(anyString())).thenReturn(entries);
    when(logAnalyzer.summarizeForLlm(any())).thenReturn("LOG");
    when(codeContext.extractFileReferences(entries))
        .thenReturn(List.of(new FileReference("UserService.java", 42)));
    when(codeContext.resolveRepoPath("/repo", "UserService.java")).thenReturn(path);
    when(codeContext.summarizeForLlm(any())).thenReturn("CODE");
    when(gitAnalyzer.blameFile("/repo", path, "main"))
        .thenReturn("bbbb2222 (bo) L41: a\nbbbb2222 (bo) L42: b\n");
    when(gitAnalyzer.getRecentCommits(eq("/repo"), eq("main"), any())).thenReturn(commits);
    when(gitAnalyzer.summarizeForLlm(commits)).thenReturn("GIT SUMMARY");
    when(llmProvider.analyze(anyString()))
        .thenReturn("{\"rootCause\":\"bug\",\"severity\":\"HIGH\",\"recommendations\":[]}");
    when(llmProvider.name()).thenReturn("test");

    RcaResponse response = rcaService.analyze(request);

    assertThat(response.suspectCommits())
        .singleElement()
        .satisfies(
            s -> {
              assertThat(s.commitId()).isEqualTo("bbbb2222");
              assertThat(s.reasons()).contains("last changed the lines around UserService.java:42");
            });
    verify(promptService)
        .renderRcaPrompt(
            org.mockito.ArgumentMatchers.argThat(
                vars ->
                    vars.get("gitSummary").contains("BLAME ANALYSIS")
                        && vars.get("gitSummary").contains("--- " + path + " ---")
                        && vars.get("gitSummary").contains("[bbbb2222] bo - cache users")));
    assertThat(history.find(response.analysisId()).orElseThrow().result().suspectCommits())
        .hasSize(1);
  }

  @Test
  void analyze_noRepoPath_skipsGitAnalysis() throws Exception {
    RcaRequest request = new RcaRequest("issue", null, "ERROR", null, null, null);
    List<LogEntry> entries =
        List.of(new LogEntry(Instant.now(), "ERROR", "err", "", java.util.Map.of()));

    when(logAnalyzer.analyze(anyString())).thenReturn(entries);
    when(logAnalyzer.summarizeForLlm(any())).thenReturn("LOG");
    when(llmProvider.analyze(anyString()))
        .thenReturn(
            "{\"rootCause\":\"test\",\"severity\":\"LOW\",\"evidenceFromLogs\":[],\"recommendations\":[]}");
    when(llmProvider.name()).thenReturn("test");

    RcaResponse response = rcaService.analyze(request);

    assertThat(response.relatedCommits()).isEmpty();
    verify(gitAnalyzer, never()).getRecentCommits(anyString(), anyString());
  }

  @Test
  void analyze_blankRepoPath_skipsGitAnalysis() throws Exception {
    RcaRequest request = new RcaRequest("issue", null, "ERROR", "  ", null, null);
    List<LogEntry> entries =
        List.of(new LogEntry(Instant.now(), "ERROR", "err", "", java.util.Map.of()));

    when(logAnalyzer.analyze(anyString())).thenReturn(entries);
    when(logAnalyzer.summarizeForLlm(any())).thenReturn("LOG");
    when(llmProvider.analyze(anyString()))
        .thenReturn(
            "{\"rootCause\":\"test\",\"severity\":\"LOW\",\"evidenceFromLogs\":[],\"recommendations\":[]}");
    when(llmProvider.name()).thenReturn("test");

    RcaResponse response = rcaService.analyze(request);

    assertThat(response.relatedCommits()).isEmpty();
  }

  @Test
  void analyze_repoResolveFails_throwsRepoResolutionFailed() throws Exception {
    RcaRequest request = new RcaRequest("issue", null, "ERROR", "/missing-repo", "main", null);

    when(repoResolver.resolve("/missing-repo", "main"))
        .thenThrow(new RuntimeException("clone failed"));

    assertThatThrownBy(() -> rcaService.analyze(request))
        .isInstanceOf(RcaException.RepoResolutionFailed.class)
        .hasMessageContaining("/missing-repo")
        .hasCauseInstanceOf(RuntimeException.class);
  }

  @Test
  void analyze_gitAnalyzerThrows_continuesGracefully() throws Exception {
    RcaRequest request = new RcaRequest("issue", null, "ERROR", "/repo", "main", null);
    List<LogEntry> entries =
        List.of(new LogEntry(Instant.now(), "ERROR", "err", "", java.util.Map.of()));

    when(repoResolver.resolve("/repo", "main")).thenReturn(new ResolvedRepo("/repo", false));
    when(logAnalyzer.analyze(anyString())).thenReturn(entries);
    when(logAnalyzer.summarizeForLlm(any())).thenReturn("LOG");
    when(gitAnalyzer.getRecentCommits("/repo", "main"))
        .thenThrow(new RuntimeException("repo not found"));
    when(llmProvider.analyze(anyString()))
        .thenReturn(
            "{\"rootCause\":\"test\",\"severity\":\"LOW\",\"evidenceFromLogs\":[],\"recommendations\":[]}");
    when(llmProvider.name()).thenReturn("test");

    RcaResponse response = rcaService.analyze(request);

    assertThat(response.rootCause()).isEqualTo("test");
    assertThat(response.relatedCommits()).isEmpty();
  }

  @Test
  void analyze_logAnalyzerThrows_continuesGracefully() throws Exception {
    RcaRequest request = new RcaRequest("issue", "/bad/path", null, null, null, null);

    when(logAnalyzer.analyzeFromFile("/bad/path"))
        .thenThrow(new RuntimeException("file not found"));
    when(llmProvider.analyze(anyString()))
        .thenReturn(
            "{\"rootCause\":\"test\",\"severity\":\"LOW\",\"evidenceFromLogs\":[],\"recommendations\":[]}");
    when(llmProvider.name()).thenReturn("test");

    RcaResponse response = rcaService.analyze(request);

    assertThat(response.rootCause()).isEqualTo("test");
  }

  @Test
  void analyze_llmReturnsNonJson_returnsRawResponse() {
    RcaRequest request = new RcaRequest("issue", null, "ERROR", null, null, null);
    List<LogEntry> entries =
        List.of(new LogEntry(Instant.now(), "ERROR", "err", "", java.util.Map.of()));

    when(logAnalyzer.analyze(anyString())).thenReturn(entries);
    when(logAnalyzer.summarizeForLlm(any())).thenReturn("LOG");
    when(llmProvider.analyze(anyString())).thenReturn("I cannot parse this as JSON");
    when(llmProvider.name()).thenReturn("test");

    RcaResponse response = rcaService.analyze(request);

    assertThat(response.rootCause()).isEqualTo("I cannot parse this as JSON");
    assertThat(response.severity()).isEqualTo("MEDIUM");
  }

  @Test
  void analyze_llmReturnsJsonWithMarkdown_extractsJson() {
    RcaRequest request = new RcaRequest("issue", null, "ERROR", null, null, null);
    List<LogEntry> entries =
        List.of(new LogEntry(Instant.now(), "ERROR", "err", "", java.util.Map.of()));

    when(logAnalyzer.analyze(anyString())).thenReturn(entries);
    when(logAnalyzer.summarizeForLlm(any())).thenReturn("LOG");
    when(llmProvider.analyze(anyString()))
        .thenReturn(
            "Here's my analysis:\n{\"rootCause\":\"extracted\",\"severity\":\"CRITICAL\",\"evidenceFromLogs\":[\"log1\"],\"recommendations\":[\"fix1\"]}\nEnd.");
    when(llmProvider.name()).thenReturn("test");

    RcaResponse response = rcaService.analyze(request);

    assertThat(response.rootCause()).isEqualTo("extracted");
    assertThat(response.severity()).isEqualTo("CRITICAL");
    assertThat(response.evidenceFromLogs()).contains("log1");
    assertThat(response.recommendations()).contains("fix1");
  }

  @Test
  void analyze_emptyLogContent_treatedAsNoLog() {
    RcaRequest request = new RcaRequest("issue", null, "  ", null, null, null);

    when(llmProvider.analyze(anyString()))
        .thenReturn(
            "{\"rootCause\":\"no logs\",\"severity\":\"LOW\",\"evidenceFromLogs\":[],\"recommendations\":[]}");
    when(llmProvider.name()).thenReturn("test");

    RcaResponse response = rcaService.analyze(request);

    assertThat(response.rootCause()).isEqualTo("no logs");
    verify(logAnalyzer, never()).analyze(anyString());
  }

  @Test
  void analyze_emptyLogFilePath_usesLogContent() {
    RcaRequest request = new RcaRequest("issue", "  ", "ERROR log content", null, null, null);
    List<LogEntry> entries =
        List.of(new LogEntry(Instant.now(), "ERROR", "err", "", java.util.Map.of()));

    when(logAnalyzer.analyze("ERROR log content")).thenReturn(entries);
    when(logAnalyzer.summarizeForLlm(any())).thenReturn("LOG");
    when(llmProvider.analyze(anyString()))
        .thenReturn(
            "{\"rootCause\":\"from content\",\"severity\":\"MEDIUM\",\"evidenceFromLogs\":[],\"recommendations\":[]}");
    when(llmProvider.name()).thenReturn("test");

    RcaResponse response = rcaService.analyze(request);

    assertThat(response.rootCause()).isEqualTo("from content");
  }

  @Test
  void analyze_responseHasTimestamp() {
    RcaRequest request = new RcaRequest("issue", null, null, null, null, null);

    when(llmProvider.analyze(anyString()))
        .thenReturn(
            "{\"rootCause\":\"test\",\"severity\":\"LOW\",\"evidenceFromLogs\":[],\"recommendations\":[]}");
    when(llmProvider.name()).thenReturn("test");

    Instant before = Instant.now();
    RcaResponse response = rcaService.analyze(request);

    assertThat(response.analyzedAt()).isAfterOrEqualTo(before);
  }

  @Test
  @SuppressWarnings("unchecked")
  void analyze_addsReviewedSimilarIncidentsToPrompt_butEvalRunsDoNot() {
    when(llmProvider.analyze(anyString()))
        .thenReturn("{\"rootCause\":\"pool too small\",\"severity\":\"HIGH\"}");
    when(llmProvider.name()).thenReturn("test");
    RcaResponse past =
        rcaService.analyze(
            new RcaRequest("Orders API times out at peak", null, null, null, null, null));
    history.recordFeedback(past.analysisId(), FeedbackVerdict.CORRECT, "HikariPool max size was 5");
    RcaRequest again =
        new RcaRequest(
            "Orders API times out again, HikariPool pool exhausted", null, null, null, null, null);

    rcaService.analyze(again);
    rcaService.analyzeWithoutSaving(again);

    ArgumentCaptor<Map<String, String>> vars = ArgumentCaptor.forClass(Map.class);
    verify(promptService, times(3)).renderRcaPrompt(vars.capture());
    List<Map<String, String>> calls = vars.getAllValues();
    assertThat(calls.get(0).get("pastIncidents")).isEmpty();
    assertThat(calls.get(1).get("pastIncidents"))
        .startsWith("PAST INCIDENTS REVIEWED BY THE TEAM")
        .contains("Orders API times out at peak")
        .contains("HikariPool max size was 5");
    assertThat(calls.get(2).get("pastIncidents")).isEmpty();
  }
}
