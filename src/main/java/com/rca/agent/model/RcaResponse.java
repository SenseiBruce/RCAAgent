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
 * @param suspectCommits commits from the time window that changed the files or lines in the errors,
 *     most likely first; empty when none did or no repository was given
 */
public record RcaResponse(
    String rootCause,
    String severity,
    List<String> evidenceFromLogs,
    List<CodeSnippet> codeSnippets,
    List<GitChange> relatedCommits,
    List<String> recommendations,
    Instant analyzedAt,
    String analysisId,
    List<SuspectCommit> suspectCommits) {

  /** Normalizes a missing suspect list, as in analyses saved before it existed, to empty. */
  public RcaResponse {
    suspectCommits = suspectCommits == null ? List.of() : List.copyOf(suspectCommits);
  }

  /**
   * Creates a response with no suspect commits.
   *
   * @param rootCause the root cause
   * @param severity the severity
   * @param evidenceFromLogs supporting log lines
   * @param codeSnippets code at the error locations
   * @param relatedCommits recent commits
   * @param recommendations suggested actions
   * @param analyzedAt when the analysis ran
   * @param analysisId history id, or {@code null}
   */
  public RcaResponse(
      String rootCause,
      String severity,
      List<String> evidenceFromLogs,
      List<CodeSnippet> codeSnippets,
      List<GitChange> relatedCommits,
      List<String> recommendations,
      Instant analyzedAt,
      String analysisId) {
    this(
        rootCause,
        severity,
        evidenceFromLogs,
        codeSnippets,
        relatedCommits,
        recommendations,
        analyzedAt,
        analysisId,
        List.of());
  }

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
        id,
        suspectCommits);
  }

  /**
   * Returns a copy of this response with the given suspect commits.
   *
   * @param suspects the suspect commits, most likely first
   * @return the copy
   */
  public RcaResponse withSuspectCommits(List<SuspectCommit> suspects) {
    return new RcaResponse(
        rootCause,
        severity,
        evidenceFromLogs,
        codeSnippets,
        relatedCommits,
        recommendations,
        analyzedAt,
        analysisId,
        suspects);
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

  /**
   * A recent commit that touched what failed.
   *
   * @param commitId short commit hash (8 characters)
   * @param author commit author name
   * @param message commit message summary
   * @param timestamp when the commit was made
   * @param reasons why it is a suspect, such as which error lines it last changed
   */
  public record SuspectCommit(
      String commitId, String author, String message, Instant timestamp, List<String> reasons) {}
}
