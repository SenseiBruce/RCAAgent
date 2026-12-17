package com.rca.agent.history;

import com.rca.agent.model.RcaResponse;
import java.time.Instant;

/**
 * One saved analysis. Raw log content is never stored, only the request's description and repo.
 *
 * @param id unique id (UUID)
 * @param source what started the analysis, such as {@code api}, {@code chat} or a webhook name
 * @param createdAt when the analysis was saved
 * @param issueDescription the issue description from the request
 * @param repoPath the repository path or URL from the request, if any
 * @param branch the branch from the request, if any
 * @param result the full analysis result
 * @param feedback the latest review of this analysis, or {@code null} when nobody has reviewed it
 * @param postmortemIssue the GitHub issue its postmortem draft was opened as, or {@code null}
 */
public record AnalysisRecord(
    String id,
    String source,
    Instant createdAt,
    String issueDescription,
    String repoPath,
    String branch,
    RcaResponse result,
    AnalysisFeedback feedback,
    PostmortemIssue postmortemIssue) {

  /** Creates a record whose postmortem has not been opened as an issue. */
  public AnalysisRecord(
      String id,
      String source,
      Instant createdAt,
      String issueDescription,
      String repoPath,
      String branch,
      RcaResponse result,
      AnalysisFeedback feedback) {
    this(id, source, createdAt, issueDescription, repoPath, branch, result, feedback, null);
  }

  /** Creates a record that has not been reviewed yet. */
  public AnalysisRecord(
      String id,
      String source,
      Instant createdAt,
      String issueDescription,
      String repoPath,
      String branch,
      RcaResponse result) {
    this(id, source, createdAt, issueDescription, repoPath, branch, result, null);
  }

  /**
   * Returns a copy of this record with the given review.
   *
   * @param newFeedback the review, or {@code null} to remove it
   * @return a copy carrying {@code newFeedback}
   */
  public AnalysisRecord withFeedback(AnalysisFeedback newFeedback) {
    return new AnalysisRecord(
        id,
        source,
        createdAt,
        issueDescription,
        repoPath,
        branch,
        result,
        newFeedback,
        postmortemIssue);
  }

  /**
   * Returns a copy of this record with the given postmortem issue.
   *
   * @param issue the issue its postmortem was opened as
   * @return a copy carrying {@code issue}
   */
  public AnalysisRecord withPostmortemIssue(PostmortemIssue issue) {
    return new AnalysisRecord(
        id, source, createdAt, issueDescription, repoPath, branch, result, feedback, issue);
  }
}
