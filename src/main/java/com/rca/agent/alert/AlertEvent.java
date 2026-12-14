package com.rca.agent.alert;

import com.rca.agent.model.RcaRequest;

/**
 * An alert turned into the inputs for one analysis.
 *
 * @param source short name of what sent the alert, such as {@code github-actions} or {@code sentry}
 * @param issueDescription description to analyze
 * @param logContent log lines from the alert, or {@code null}
 * @param repo repository path or URL to analyze, or {@code null}
 * @param branch branch to analyze, or {@code null} for the default
 * @param timeWindow time window spec for commit correlation, or {@code null}
 * @param link link back to the alert, shown in Slack, or {@code null}
 * @param workflowRun the GitHub Actions run, when the alert came from one
 * @param fingerprint identifies repeats of the same alert, such as the same failing commit or the
 *     same Sentry issue, or {@code null} when repeats can't be told apart
 */
public record AlertEvent(
    String source,
    String issueDescription,
    String logContent,
    String repo,
    String branch,
    String timeWindow,
    String link,
    WorkflowRun workflowRun,
    String fingerprint) {

  /** An alert with no fingerprint, so it is never treated as a repeat. */
  public AlertEvent(
      String source,
      String issueDescription,
      String logContent,
      String repo,
      String branch,
      String timeWindow,
      String link,
      WorkflowRun workflowRun) {
    this(source, issueDescription, logContent, repo, branch, timeWindow, link, workflowRun, null);
  }

  /**
   * A GitHub Actions workflow run.
   *
   * @param repoFullName {@code owner/name}
   * @param runId the run id
   */
  public record WorkflowRun(String repoFullName, long runId) {}

  /**
   * Builds the analysis request, adding extra log lines when given.
   *
   * @param extraLogs log lines fetched after the alert arrived, or {@code null}
   * @return the request for {@code RcaService}
   */
  public RcaRequest toRequest(String extraLogs) {
    String logs = logContent;
    if (extraLogs != null && !extraLogs.isBlank()) {
      logs = logs == null || logs.isBlank() ? extraLogs : logs + "\n" + extraLogs;
    }
    return new RcaRequest(issueDescription, null, logs, repo, branch, timeWindow);
  }
}
