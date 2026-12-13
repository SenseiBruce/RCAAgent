package com.rca.agent.eval;

import com.rca.agent.model.RcaResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Scores an analysis against a case's expectations.
 *
 * <p>The score is a weighted sum: half for the share of expected keywords found in the root cause
 * or evidence, three tenths for a matching severity, and one fifth for giving enough
 * recommendations. Parts with no expectation count as met.
 */
public final class EvalScorer {

  static final double KEYWORD_WEIGHT = 0.5;
  static final double SEVERITY_WEIGHT = 0.3;
  static final double RECOMMENDATION_WEIGHT = 0.2;

  private EvalScorer() {}

  /**
   * Scores one analysis.
   *
   * @param evalCase the case and its expectations
   * @param response the analysis to score
   * @param passThreshold score needed to pass
   * @param durationMs how long the analysis took
   * @return the scored result
   */
  public static EvalCaseResult score(
      EvalCase evalCase, RcaResponse response, double passThreshold, long durationMs) {
    EvalCase.Expectation expected = evalCase.expected();
    String haystack = searchableText(response);

    List<String> matched = new ArrayList<>();
    List<String> missing = new ArrayList<>();
    for (String keyword : expected.rootCauseKeywords()) {
      if (matchesAny(haystack, keyword)) {
        matched.add(keyword);
      } else {
        missing.add(keyword);
      }
    }
    double keywordShare =
        expected.rootCauseKeywords().isEmpty()
            ? 1.0
            : (double) matched.size() / expected.rootCauseKeywords().size();

    String severity = response.severity() == null ? "" : response.severity().trim();
    boolean severityMatched =
        expected.severities().isEmpty()
            || expected.severities().stream().anyMatch(s -> s.equalsIgnoreCase(severity));

    int recommendations =
        response.recommendations() == null
            ? 0
            : (int)
                response.recommendations().stream().filter(r -> r != null && !r.isBlank()).count();
    boolean enoughRecommendations = recommendations >= expected.minRecommendations();

    double score =
        KEYWORD_WEIGHT * keywordShare
            + (severityMatched ? SEVERITY_WEIGHT : 0.0)
            + (enoughRecommendations ? RECOMMENDATION_WEIGHT : 0.0);
    score = Math.round(score * 1000.0) / 1000.0;

    return new EvalCaseResult(
        evalCase.id(),
        evalCase.title(),
        score >= passThreshold,
        score,
        severityMatched,
        List.copyOf(matched),
        List.copyOf(missing),
        response.severity(),
        response.rootCause(),
        null,
        durationMs);
  }

  /**
   * Builds the result for a case whose analysis threw.
   *
   * @param evalCase the case
   * @param error what went wrong
   * @param durationMs how long it ran before failing
   * @return a failed result with score 0
   */
  public static EvalCaseResult failed(EvalCase evalCase, String error, long durationMs) {
    return new EvalCaseResult(
        evalCase.id(),
        evalCase.title(),
        false,
        0.0,
        false,
        List.of(),
        List.copyOf(evalCase.expected().rootCauseKeywords()),
        null,
        null,
        error,
        durationMs);
  }

  private static String searchableText(RcaResponse response) {
    StringBuilder sb = new StringBuilder();
    if (response.rootCause() != null) {
      sb.append(response.rootCause()).append('\n');
    }
    if (response.evidenceFromLogs() != null) {
      response.evidenceFromLogs().forEach(e -> sb.append(e).append('\n'));
    }
    return sb.toString().toLowerCase(Locale.ROOT);
  }

  private static boolean matchesAny(String haystack, String keyword) {
    for (String option : keyword.split("\\|")) {
      String needle = option.trim().toLowerCase(Locale.ROOT);
      if (!needle.isEmpty() && haystack.contains(needle)) {
        return true;
      }
    }
    return false;
  }
}
