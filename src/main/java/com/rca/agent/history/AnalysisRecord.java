package com.rca.agent.history;

import com.rca.agent.model.RcaResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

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
 * @param postmortemIssues the GitHub issues its postmortem draft was opened as, one per repository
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
    List<PostmortemIssue> postmortemIssues) {

  /** Normalizes a missing issue list, as in analyses saved before it existed, to empty. */
  public AnalysisRecord {
    postmortemIssues = postmortemIssues == null ? List.of() : List.copyOf(postmortemIssues);
  }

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
        postmortemIssues);
  }

  /**
   * Finds the issue this analysis's postmortem was opened as in a repository.
   *
   * @param repo {@code owner/name}, compared without regard to case
   * @return the issue, if there is one
   */
  public Optional<PostmortemIssue> postmortemIssueIn(String repo) {
    return postmortemIssues.stream().filter(i -> i.repo().equalsIgnoreCase(repo)).findFirst();
  }

  /**
   * Returns a copy of this record with the given postmortem issue added, replacing any earlier one
   * in the same repository.
   *
   * @param issue the issue its postmortem was opened as
   * @return a copy carrying {@code issue}
   */
  public AnalysisRecord withPostmortemIssue(PostmortemIssue issue) {
    List<PostmortemIssue> issues = new ArrayList<>(postmortemIssues);
    issues.removeIf(i -> i.repo().equalsIgnoreCase(issue.repo()));
    issues.add(issue);
    return new AnalysisRecord(
        id, source, createdAt, issueDescription, repoPath, branch, result, feedback, issues);
  }
}
