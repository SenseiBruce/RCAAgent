package com.rca.agent.eval;

import java.util.List;

/**
 * The score of one case in an evaluation run.
 *
 * @param id case id
 * @param title case title
 * @param passed whether the score reached the pass threshold
 * @param score 0.0 to 1.0
 * @param severityMatched whether the severity was one of the expected ones
 * @param matchedKeywords expected keywords found in the root cause or evidence
 * @param missingKeywords expected keywords that were not found
 * @param actualSeverity the severity the analysis gave
 * @param rootCause the root cause the analysis gave
 * @param error why the analysis failed, or {@code null}
 * @param durationMs how long the analysis took
 */
public record EvalCaseResult(
    String id,
    String title,
    boolean passed,
    double score,
    boolean severityMatched,
    List<String> matchedKeywords,
    List<String> missingKeywords,
    String actualSeverity,
    String rootCause,
    String error,
    long durationMs) {}
