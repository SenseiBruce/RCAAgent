package com.rca.agent.eval;

import com.rca.agent.model.RcaRequest;
import java.util.List;

/**
 * One past incident with the answer a good analysis should reach.
 *
 * @param id short unique id, such as {@code db-pool-exhausted}
 * @param title one-line name for reports
 * @param issueDescription what the on-call engineer reported
 * @param logContent the logs from the incident
 * @param expected what a correct analysis contains
 */
public record EvalCase(
    String id, String title, String issueDescription, String logContent, Expectation expected) {

  /**
   * What a correct analysis contains.
   *
   * @param severities severities that count as right, such as {@code ["HIGH", "CRITICAL"]}; empty
   *     means any severity is fine
   * @param rootCauseKeywords words or phrases the root cause or evidence should mention; each entry
   *     may list alternatives separated by {@code |}, such as {@code "pool|connections"}
   * @param minRecommendations how many recommendations the analysis should give at least
   */
  public record Expectation(
      List<String> severities, List<String> rootCauseKeywords, Integer minRecommendations) {

    public Expectation {
      severities = severities == null ? List.of() : List.copyOf(severities);
      rootCauseKeywords = rootCauseKeywords == null ? List.of() : List.copyOf(rootCauseKeywords);
      minRecommendations = minRecommendations == null ? 1 : minRecommendations;
    }
  }

  /** Builds the analysis request for this case; evaluation runs never use a repository. */
  public RcaRequest toRequest() {
    return new RcaRequest(issueDescription, null, logContent, null, null, null);
  }
}
