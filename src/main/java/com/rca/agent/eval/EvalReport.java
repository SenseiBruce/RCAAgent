package com.rca.agent.eval;

import java.time.Instant;
import java.util.List;

/**
 * The result of one evaluation run.
 *
 * @param provider the LLM provider that answered
 * @param startedAt when the run started
 * @param passThreshold score a case needs to pass
 * @param total number of cases run
 * @param passed number of cases that passed
 * @param averageScore mean score over all cases, 0.0 to 1.0
 * @param results one entry per case, in run order
 * @param id the run's id, for {@code GET /api/v1/rca/eval/runs/{id}}
 * @param comparison how this run did against the previous run with the same provider, or {@code
 *     null} when there is none
 */
public record EvalReport(
    String provider,
    Instant startedAt,
    double passThreshold,
    int total,
    int passed,
    double averageScore,
    List<EvalCaseResult> results,
    String id,
    EvalComparison comparison) {

  /**
   * Creates a report that has no id or comparison yet.
   *
   * @param provider the LLM provider that answered
   * @param startedAt when the run started
   * @param passThreshold score a case needs to pass
   * @param total number of cases run
   * @param passed number of cases that passed
   * @param averageScore mean score over all cases
   * @param results one entry per case, in run order
   */
  public EvalReport(
      String provider,
      Instant startedAt,
      double passThreshold,
      int total,
      int passed,
      double averageScore,
      List<EvalCaseResult> results) {
    this(provider, startedAt, passThreshold, total, passed, averageScore, results, null, null);
  }

  /**
   * Returns this report with its id and comparison set.
   *
   * @param runId the run's id
   * @param against the comparison with the previous run, or {@code null}
   * @return the new report
   */
  public EvalReport withRun(String runId, EvalComparison against) {
    return new EvalReport(
        provider, startedAt, passThreshold, total, passed, averageScore, results, runId, against);
  }
}
