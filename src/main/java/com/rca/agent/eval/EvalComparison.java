package com.rca.agent.eval;

import java.time.Instant;
import java.util.List;

/**
 * How an evaluation run did against the previous run with the same provider, over the cases both
 * runs scored.
 *
 * @param previousRunId id of the run compared with
 * @param previousStartedAt when that run started
 * @param comparedCases number of cases both runs scored
 * @param passedBefore cases that passed in the previous run, among the compared ones
 * @param passedNow cases that passed in this run, among the compared ones
 * @param averageScoreBefore mean score of the compared cases in the previous run
 * @param averageScoreNow mean score of the compared cases in this run
 * @param newlyFailing ids of cases that passed before and fail now
 * @param newlyPassing ids of cases that failed before and pass now
 * @param biggestDrops up to 5 cases whose score fell by 0.1 or more, largest drop first
 */
public record EvalComparison(
    String previousRunId,
    Instant previousStartedAt,
    int comparedCases,
    int passedBefore,
    int passedNow,
    double averageScoreBefore,
    double averageScoreNow,
    List<String> newlyFailing,
    List<String> newlyPassing,
    List<ScoreChange> biggestDrops) {

  /**
   * One case's score in both runs.
   *
   * @param id case id
   * @param before score in the previous run
   * @param after score in this run
   */
  public record ScoreChange(String id, double before, double after) {}
}
