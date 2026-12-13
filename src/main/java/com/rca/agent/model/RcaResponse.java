package com.rca.agent.model;

import java.time.Instant;
import java.util.List;

/**
 * Response payload containing root cause analysis results.
 *
 * @param rootCause LLM-generated explanation of the root cause
 * @param severity issue severity (CRITICAL, HIGH, MEDIUM, LOW)
 * @param evidenceFromLogs relevant log lines supporting the root cause determination
 * @param codeSnippets source code snippets at the error locations
 * @param relatedCommits recent git commits that may be related to the issue
 * @param recommendations suggested actions to resolve the issue
 * @param analyzedAt timestamp when the analysis was performed
 * @param analysisId id of the saved analysis in the history store, or {@code null} when history is
 *     disabled or the response has not been saved yet
 */
public record RcaResponse(
    String rootCause,
    String severity,
    List<String> evidenceFromLogs,
    List<CodeSnippet> codeSnippets,
    List<GitChange> relatedCommits,
    List<String> recommendations,
    Instant analyzedAt,
    String analysisId) {

  /** Creates a response that has not been saved to the history store yet. */
  public RcaResponse(
      String rootCause,
      String severity,
      List<String> evidenceFromLogs,
      List<CodeSnippet> codeSnippets,
      List<GitChange> relatedCommits,
      List<String> recommendations,
      Instant analyzedAt) {
    this(
        rootCause,
        severity,
        evidenceFromLogs,
        codeSnippets,
        relatedCommits,
        recommendations,
        analyzedAt,
        null);
  }

  /**
   * Returns a copy of this response carrying the given history id.
   *
   * @param id the id the history store assigned
   * @return a copy with {@code analysisId} set
   */
  public RcaResponse withAnalysisId(String id) {
    return new RcaResponse(
        rootCause,
        severity,
        evidenceFromLogs,
        codeSnippets,
        relatedCommits,
        recommendations,
        analyzedAt,
        id);
  }

  /**
   * A source code snippet extracted from the repository at the error location.
   *
   * @param filePath relative path to the file in the repository
   * @param lineNumber the error line number
   * @param snippet surrounding source code with the error line marked
   */
  public record CodeSnippet(String filePath, int lineNumber, String snippet) {}

  /**
   * Represents a git commit related to the analyzed issue.
   *
   * @param commitId short commit hash (8 characters)
   * @param author commit author name
   * @param message commit message summary
   * @param timestamp when the commit was made
   * @param filesChanged list of file paths modified in this commit
   */
  public record GitChange(
      String commitId,
      String author,
      String message,
      Instant timestamp,
      List<String> filesChanged) {}
}
