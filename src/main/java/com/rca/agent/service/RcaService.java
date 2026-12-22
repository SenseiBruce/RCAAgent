package com.rca.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rca.agent.analyzer.code.CodeContextService;
import com.rca.agent.analyzer.code.FileReference;
import com.rca.agent.analyzer.git.GitAnalyzerService;
import com.rca.agent.analyzer.git.RepoResolver;
import com.rca.agent.analyzer.git.RepoResolver.ResolvedRepo;
import com.rca.agent.analyzer.git.SuspectCommitRanker;
import com.rca.agent.analyzer.git.TimeWindowParser;
import com.rca.agent.analyzer.git.TimeWindowParser.TimeRange;
import com.rca.agent.analyzer.log.LogAnalyzerService;
import com.rca.agent.analyzer.log.LogEntry;
import com.rca.agent.history.AnalysisHistoryService;
import com.rca.agent.llm.LlmProvider;
import com.rca.agent.model.RcaRequest;
import com.rca.agent.model.RcaResponse;
import com.rca.agent.model.RcaResponse.CodeSnippet;
import com.rca.agent.model.RcaResponse.GitChange;
import com.rca.agent.model.RcaResponse.SuspectCommit;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Orchestrates the complete root cause analysis workflow.
 *
 * <p>Coordinates log analysis, source code extraction, git history analysis, and LLM-based
 * reasoning to produce a structured root cause determination. Supports both local repo paths and
 * remote git URLs.
 */
@Service
public class RcaService {

  /** How many error locations are looked up and blamed. */
  private static final int MAX_BLAMED_FILES = 5;

  private static final Logger log = LoggerFactory.getLogger(RcaService.class);
  private final LogAnalyzerService logAnalyzer;
  private final GitAnalyzerService gitAnalyzer;
  private final CodeContextService codeContext;
  private final RepoResolver repoResolver;
  private final PromptService promptService;
  private final LlmProvider llmProvider;
  private final AnalysisHistoryService history;
  private final AnalysisCache cache;
  private final ObjectMapper objectMapper = new ObjectMapper();
  private final Timer analysisTimer;
  private final Counter analysisCounter;
  private final Counter analysisErrorCounter;

  /** Creates the service with no cache of recent analyses. */
  public RcaService(
      LogAnalyzerService logAnalyzer,
      GitAnalyzerService gitAnalyzer,
      CodeContextService codeContext,
      RepoResolver repoResolver,
      PromptService promptService,
      LlmProvider llmProvider,
      AnalysisHistoryService history,
      MeterRegistry meterRegistry) {
    this(
        logAnalyzer,
        gitAnalyzer,
        codeContext,
        repoResolver,
        promptService,
        llmProvider,
        history,
        meterRegistry,
        AnalysisCache.disabled());
  }

  /** Creates the service; a repeat of a recent request gets the answer {@code cache} kept. */
  @Autowired
  public RcaService(
      LogAnalyzerService logAnalyzer,
      GitAnalyzerService gitAnalyzer,
      CodeContextService codeContext,
      RepoResolver repoResolver,
      PromptService promptService,
      LlmProvider llmProvider,
      AnalysisHistoryService history,
      MeterRegistry meterRegistry,
      AnalysisCache cache) {
    this.cache = cache == null ? AnalysisCache.disabled() : cache;
    this.logAnalyzer = logAnalyzer;
    this.gitAnalyzer = gitAnalyzer;
    this.codeContext = codeContext;
    this.repoResolver = repoResolver;
    this.promptService = promptService;
    this.llmProvider = llmProvider;
    this.history = history;
    this.analysisTimer =
        Timer.builder("rca.analysis.duration")
            .description("Time taken for RCA analysis")
            .register(meterRegistry);
    this.analysisCounter =
        Counter.builder("rca.analysis.total")
            .description("Total RCA analyses performed")
            .register(meterRegistry);
    this.analysisErrorCounter =
        Counter.builder("rca.analysis.errors")
            .description("Total RCA analysis errors")
            .register(meterRegistry);
  }

  /**
   * Performs a full root cause analysis for the given request.
   *
   * @param request the analysis request containing issue details, logs, and repo info
   * @return structured response with root cause, severity, evidence, and recommendations
   */
  public RcaResponse analyze(RcaRequest request) {
    return analyze(request, "api");
  }

  /**
   * Performs a full root cause analysis and saves the result to the analysis history.
   *
   * <p>The same request sent again within the cache's time to live gets the earlier answer, with
   * the same {@code analysisId}, without another LLM call or another saved analysis; see {@link
   * AnalysisCache}.
   *
   * @param request the analysis request containing issue details, logs, and repo info
   * @param source what started the analysis, such as {@code api} or {@code chat}
   * @return structured response; {@code analysisId} is set when history is enabled
   */
  public RcaResponse analyze(RcaRequest request, String source) {
    return cache.getOrAnalyze(
        request,
        this::stillSaved,
        () -> {
          RcaResponse response = timedAnalyze(request, true);
          return history == null ? response : history.save(request, response, source);
        });
  }

  /** A cached answer whose saved analysis was deleted since is not given again. */
  private boolean stillSaved(RcaResponse response) {
    String id = response.analysisId();
    return id == null || history == null || history.find(id).isPresent();
  }

  /**
   * Performs a full root cause analysis without saving it to the analysis history, and without
   * reviewed past incidents in the prompt. Used by the evaluation set so test runs don't fill the
   * history and scores don't depend on it.
   *
   * @param request the analysis request containing issue details, logs, and repo info
   * @return structured response with no {@code analysisId}
   */
  public RcaResponse analyzeWithoutSaving(RcaRequest request) {
    return timedAnalyze(request, false);
  }

  private RcaResponse timedAnalyze(RcaRequest request, boolean usePastIncidents) {
    return analysisTimer.record(
        () -> {
          try {
            return doAnalyze(request, usePastIncidents);
          } catch (RuntimeException e) {
            analysisErrorCounter.increment();
            throw e;
          }
        });
  }

  private RcaResponse doAnalyze(RcaRequest request, boolean usePastIncidents) {
    // Secrets pasted into the issue description stay out of the prompt and this service's logs
    String issueDescription = logAnalyzer.redactForLlm(request.issueDescription());
    log.info("Starting RCA analysis for issue: {}", issueDescription);
    analysisCounter.increment();

    // Step 0: Resolve repo (clone if remote URL)
    ResolvedRepo resolvedRepo = resolveRepo(request);
    String repoPath = resolvedRepo != null ? resolvedRepo.localPath() : null;

    try {
      // Step 1: Parse logs
      List<LogEntry> logEntries = parseLogEntries(request);
      String logSummary =
          logEntries.isEmpty() ? "No log data provided." : logAnalyzer.summarizeForLlm(logEntries);

      // Step 2: Extract file references once, reuse for code + git
      List<FileReference> fileRefs =
          logEntries.isEmpty() ? List.of() : codeContext.extractFileReferences(logEntries);

      // Step 3: Get source code context
      List<CodeSnippet> codeSnippets = getCodeSnippets(repoPath, fileRefs);
      String codeContextSummary = analyzeCode(repoPath, fileRefs);

      // Step 4: Git analysis (recent commits + blame) with time-window correlation
      TimeRange timeWindow = resolveTimeWindow(request.timeWindow(), logEntries);
      List<BlamedFile> blamed = blameErrorLocations(repoPath, request.branch(), fileRefs);
      String gitSummary = analyzeGit(repoPath, request.branch(), blamed, timeWindow);
      List<GitChange> recentCommits = getCommits(repoPath, request.branch(), timeWindow);
      List<SuspectCommit> suspects =
          SuspectCommitRanker.rank(recentCommits, errorLocations(fileRefs, blamed));
      gitSummary += SuspectCommitRanker.summarizeForLlm(suspects);

      // Step 5: Reviewed past incidents that look like this one
      String pastIncidents =
          usePastIncidents && history != null
              ? history.pastIncidentsForPrompt(issueDescription + "\n" + logSummary)
              : "";

      // Step 6: Send to LLM
      String prompt =
          promptService.renderRcaPrompt(
              Map.of(
                  "issueDescription", issueDescription,
                  "logSummary", logSummary,
                  "codeContext", codeContextSummary,
                  "gitSummary", gitSummary,
                  "pastIncidents", pastIncidents));
      String llmResponse = llmProvider.analyze(prompt);

      log.info("RCA analysis complete using provider: {}", llmProvider.name());
      return parseResponse(llmResponse, codeSnippets, recentCommits).withSuspectCommits(suspects);
    } finally {
      repoResolver.cleanup(resolvedRepo);
    }
  }

  private ResolvedRepo resolveRepo(RcaRequest request) {
    if (request.repoPath() == null || request.repoPath().isBlank()) return null;
    try {
      return repoResolver.resolve(request.repoPath(), request.branch());
    } catch (Exception e) {
      log.error("Failed to resolve repo: {}", request.repoPath(), e);
      throw new RcaException.RepoResolutionFailed(request.repoPath(), e);
    }
  }

  private List<LogEntry> parseLogEntries(RcaRequest request) {
    try {
      if (request.logFilePath() != null && !request.logFilePath().isBlank()) {
        return logAnalyzer.analyzeFromFile(request.logFilePath());
      } else if (request.logContent() != null && !request.logContent().isBlank()) {
        return logAnalyzer.analyze(request.logContent());
      }
    } catch (Exception e) {
      log.error("Log parsing failed", e);
    }
    return List.of();
  }

  private List<CodeSnippet> getCodeSnippets(String repoPath, List<FileReference> refs) {
    if (repoPath == null || refs.isEmpty()) return List.of();
    try {
      Map<FileReference, String> context = codeContext.getCodeContext(repoPath, refs);
      return context.entrySet().stream()
          .map(e -> new CodeSnippet(e.getKey().filePath(), e.getKey().lineNumber(), e.getValue()))
          .toList();
    } catch (Exception e) {
      log.debug("Failed to extract code snippets", e);
      return List.of();
    }
  }

  private String analyzeCode(String repoPath, List<FileReference> refs) {
    if (repoPath == null || refs.isEmpty()) return "";
    try {
      Map<FileReference, String> context = codeContext.getCodeContext(repoPath, refs);
      return codeContext.summarizeForLlm(context);
    } catch (Exception e) {
      log.error("Code context extraction failed", e);
      return "Code context extraction failed: " + e.getMessage();
    }
  }

  private String analyzeGit(
      String repoPath, String branch, List<BlamedFile> blamed, TimeRange timeWindow) {
    if (repoPath == null) return "No git repo provided.";
    try {
      StringBuilder sb = new StringBuilder();
      List<GitChange> commits = gitAnalyzer.getRecentCommits(repoPath, branch, timeWindow);
      sb.append(gitAnalyzer.summarizeForLlm(commits));
      if (timeWindow != null) {
        sb.append("\nTIME WINDOW FILTER: ")
            .append(timeWindow.start())
            .append(" to ")
            .append(timeWindow.end())
            .append("\n");
      }

      if (!blamed.isEmpty()) {
        sb.append("\nBLAME ANALYSIS (who last changed the error locations):\n\n");
        for (BlamedFile b : blamed) {
          if (b.blame() == null) continue;
          sb.append("--- ").append(b.path()).append(" ---\n");
          sb.append(extractBlameAround(b.blame(), b.ref().lineNumber())).append("\n");
        }
      }
      return sb.toString();
    } catch (Exception e) {
      log.error("Git analysis failed", e);
      return "Git analysis failed: " + e.getMessage();
    }
  }

  /** An error location with its repository path and blame, when the file was found. */
  private record BlamedFile(FileReference ref, String path, String blame) {}

  /**
   * Blames the first error locations. A file named only by its name, as in a Java stack trace, is
   * looked up in the repository first, since blame needs its path.
   */
  private List<BlamedFile> blameErrorLocations(
      String repoPath, String branch, List<FileReference> refs) {
    if (repoPath == null || refs.isEmpty()) return List.of();
    List<BlamedFile> out = new java.util.ArrayList<>();
    for (FileReference ref : refs.stream().limit(MAX_BLAMED_FILES).toList()) {
      String resolved = codeContext.resolveRepoPath(repoPath, ref.filePath());
      String path = resolved != null ? resolved : ref.filePath();
      String blame = null;
      try {
        String text = gitAnalyzer.blameFile(repoPath, path, branch);
        if (text != null && !text.startsWith("File not found")) blame = text;
      } catch (Exception e) {
        log.debug("Blame failed for {}: {}", path, e.getMessage());
      }
      out.add(new BlamedFile(ref, path, blame));
    }
    return out;
  }

  private static List<SuspectCommitRanker.ErrorLocation> errorLocations(
      List<FileReference> refs, List<BlamedFile> blamed) {
    List<SuspectCommitRanker.ErrorLocation> locations = new java.util.ArrayList<>();
    for (BlamedFile b : blamed) {
      locations.add(
          new SuspectCommitRanker.ErrorLocation(
              b.path(),
              b.ref().lineNumber(),
              SuspectCommitRanker.commitsNear(b.blame(), b.ref().lineNumber())));
    }
    for (FileReference ref : refs.stream().skip(blamed.size()).limit(MAX_BLAMED_FILES).toList()) {
      locations.add(
          new SuspectCommitRanker.ErrorLocation(ref.filePath(), ref.lineNumber(), Set.of()));
    }
    return locations;
  }

  private String extractBlameAround(String fullBlame, int targetLine) {
    String[] lines = fullBlame.split("\n");
    int start = Math.max(0, targetLine - 4);
    int end = Math.min(lines.length, targetLine + 3);
    StringBuilder sb = new StringBuilder();
    for (int i = start; i < end; i++) {
      sb.append(lines[i]).append("\n");
    }
    return sb.toString();
  }

  private List<GitChange> getCommits(String repoPath, String branch, TimeRange timeWindow) {
    if (repoPath == null) return List.of();
    try {
      return gitAnalyzer.getRecentCommits(repoPath, branch, timeWindow);
    } catch (Exception e) {
      return List.of();
    }
  }

  private TimeRange resolveTimeWindow(String timeWindowSpec, List<LogEntry> logEntries) {
    // Explicit time window from request takes priority
    TimeRange explicit = TimeWindowParser.parse(timeWindowSpec);
    if (explicit != null) return explicit;

    // Auto-derive from log entry timestamps if available
    if (logEntries.size() >= 2) {
      List<Instant> timestamps = logEntries.stream().map(LogEntry::timestamp).sorted().toList();
      Instant earliest = timestamps.getFirst();
      Instant latest = timestamps.getLast();
      // Expand window by 1 hour on each side to catch related commits
      return new TimeRange(earliest.minusSeconds(3600), latest.plusSeconds(3600));
    }
    return null;
  }

  private RcaResponse parseResponse(
      String llmResponse, List<CodeSnippet> codeSnippets, List<GitChange> commits) {
    try {
      String json = extractJson(llmResponse);
      var node = objectMapper.readTree(json);
      return new RcaResponse(
          node.path("rootCause").asText("Unable to determine root cause"),
          node.path("severity").asText("MEDIUM"),
          node.path("evidenceFromLogs").findValuesAsText("evidenceFromLogs").isEmpty()
              ? extractArray(node, "evidenceFromLogs")
              : List.of(),
          codeSnippets,
          commits,
          extractArray(node, "recommendations"),
          Instant.now());
    } catch (Exception e) {
      log.warn("Could not parse LLM response as JSON, returning raw", e);
      return new RcaResponse(
          llmResponse, "MEDIUM", List.of(), codeSnippets, commits, List.of(), Instant.now());
    }
  }

  private String extractJson(String response) {
    int start = response.indexOf("{");
    int end = response.lastIndexOf("}");
    if (start >= 0 && end > start) return response.substring(start, end + 1);
    return response;
  }

  private List<String> extractArray(com.fasterxml.jackson.databind.JsonNode node, String field) {
    var arr = node.path(field);
    if (!arr.isArray()) return List.of();
    List<String> result = new java.util.ArrayList<>();
    arr.forEach(n -> result.add(n.asText()));
    return result;
  }
}
