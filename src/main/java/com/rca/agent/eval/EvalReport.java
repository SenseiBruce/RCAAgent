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
 */
public record EvalReport(
    String provider,
    Instant startedAt,
    double passThreshold,
    int total,
    int passed,
    double averageScore,
    List<EvalCaseResult> results) {}
