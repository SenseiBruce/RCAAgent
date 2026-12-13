package com.rca.agent.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.rca.agent.model.RcaResponse;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class EvalScorerTest {

  private static final EvalCase CASE =
      new EvalCase(
          "db-pool",
          "Pool exhausted",
          "Checkout times out",
          "logs",
          new EvalCase.Expectation(
              List.of("HIGH", "CRITICAL"), List.of("pool|hikari", "exhaust|timed out"), 1));

  private static RcaResponse response(String rootCause, String severity, List<String> recs) {
    return new RcaResponse(
        rootCause,
        severity,
        List.of("HikariPool-1 - Connection is not available"),
        List.of(),
        List.of(),
        recs,
        Instant.EPOCH);
  }

  @Test
  void fullMatch_scoresOneAndPasses() {
    EvalCaseResult result =
        EvalScorer.score(
            CASE,
            response("The connection pool was exhausted", "high", List.of("Raise pool size")),
            0.7,
            12);

    assertThat(result.score()).isEqualTo(1.0);
    assertThat(result.passed()).isTrue();
    assertThat(result.severityMatched()).isTrue();
    assertThat(result.matchedKeywords()).containsExactly("pool|hikari", "exhaust|timed out");
    assertThat(result.missingKeywords()).isEmpty();
    assertThat(result.durationMs()).isEqualTo(12);
  }

  @Test
  void keywordsAreAlsoFoundInEvidence() {
    EvalCaseResult result =
        EvalScorer.score(CASE, response("Slow database", "LOW", List.of()), 0.7, 0);

    // "hikari" is only in the evidence; nothing matches "exhaust|timed out".
    assertThat(result.matchedKeywords()).containsExactly("pool|hikari");
    assertThat(result.missingKeywords()).containsExactly("exhaust|timed out");
    assertThat(result.severityMatched()).isFalse();
    assertThat(result.score()).isEqualTo(0.25);
    assertThat(result.passed()).isFalse();
  }

  @Test
  void wrongSeverity_canStillPassOnKeywordsAndRecommendations() {
    EvalCaseResult result =
        EvalScorer.score(
            CASE, response("Pool exhausted", "MEDIUM", List.of("Add a timeout")), 0.7, 0);

    assertThat(result.score()).isEqualTo(0.7);
    assertThat(result.passed()).isTrue();
  }

  @Test
  void blankRecommendationsDoNotCount() {
    EvalCaseResult result =
        EvalScorer.score(CASE, response("Pool exhausted", "HIGH", List.of(" ")), 0.7, 0);

    assertThat(result.score()).isEqualTo(0.8);
  }

  @Test
  void noExpectations_countAsMet() {
    EvalCase open = new EvalCase("any", "Any", "x", null, new EvalCase.Expectation(null, null, 0));

    EvalCaseResult result = EvalScorer.score(open, response(null, null, null), 0.7, 0);

    assertThat(result.score()).isEqualTo(1.0);
  }

  @Test
  void failed_scoresZeroAndListsAllKeywordsAsMissing() {
    EvalCaseResult result = EvalScorer.failed(CASE, "RcaException", 5);

    assertThat(result.score()).isZero();
    assertThat(result.passed()).isFalse();
    assertThat(result.error()).isEqualTo("RcaException");
    assertThat(result.missingKeywords()).hasSize(2);
  }

  @Test
  void expectation_defaultsMinRecommendationsToOne() {
    assertThat(new EvalCase.Expectation(null, List.of("x"), null).minRecommendations())
        .isEqualTo(1);
  }
}
