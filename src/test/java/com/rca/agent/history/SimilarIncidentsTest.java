package com.rca.agent.history;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.rca.agent.config.RcaProperties.HistoryProperties;
import com.rca.agent.model.RcaRequest;
import com.rca.agent.model.RcaResponse;
import com.rca.agent.model.RcaResponse.CodeSnippet;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SimilarIncidentsTest {

  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-11-03T19:00:00Z"), ZoneOffset.UTC);

  private static AnalysisHistoryService history(boolean inPrompt) {
    HistoryProperties p = new HistoryProperties();
    p.setPastIncidentsInPrompt(inPrompt);
    return new AnalysisHistoryService(p, CLOCK);
  }

  private static String save(
      AnalysisHistoryService history, String description, String rootCause, String file) {
    RcaResponse response =
        new RcaResponse(
            rootCause,
            "HIGH",
            List.of(),
            file == null ? List.of() : List.of(new CodeSnippet(file, 10, "code")),
            List.of(),
            List.of("fix"),
            Instant.parse("2026-11-03T19:00:00Z"));
    RcaRequest request = new RcaRequest(description, null, null, null, null, null);
    return history.save(request, response, "api").analysisId();
  }

  private static AnalysisHistoryService poolHistory() {
    AnalysisHistoryService history = history(true);
    save(
        history,
        "Checkout requests time out under load",
        "HikariPool connection pool exhausted by a slow report query",
        "src/main/java/shop/ReportRepository.java");
    save(
        history,
        "Login returns 500 after deploy",
        "NullPointerException in UserService when the profile is missing",
        "src/main/java/shop/UserService.java");
    save(
        history,
        "Orders API times out at peak traffic",
        "Database connection pool too small; requests wait for a connection from HikariPool",
        "src/main/java/shop/OrderRepository.java");
    return history;
  }

  @Test
  void terms_splitIdentifiersAndDropNoise() {
    Map<String, Integer> terms =
        TextSimilarity.terms("ERROR HikariPool-1 timed out after 30000ms in user_service at 10:42");

    assertThat(terms)
        .containsKeys("hikaripool", "hikari", "pool", "timed", "30000ms", "user_service", "user")
        .containsKey("service")
        .doesNotContainKeys("error", "out", "after", "10", "42", "in", "at");
    assertThat(TextSimilarity.terms(null)).isEmpty();
    assertThat(TextSimilarity.terms("  ")).isEmpty();
  }

  @Test
  void cosine_isOneForSameTextAndZeroForNothingShared() {
    Map<String, Integer> a = TextSimilarity.terms("connection pool exhausted");
    Map<String, Integer> b = TextSimilarity.terms("certificate expired yesterday");
    Map<String, Double> idf = TextSimilarity.idf(List.of(a, b));

    assertThat(TextSimilarity.cosine(a, a, idf)).isCloseTo(1.0, within(1e-9));
    assertThat(TextSimilarity.cosine(a, b, idf)).isZero();
    assertThat(TextSimilarity.cosine(a, Map.of(), idf)).isZero();
  }

  @Test
  void similarTo_ranksRelatedIncidentFirstAndLeavesOutItself() {
    AnalysisHistoryService history = poolHistory();
    String target = history.search("Checkout", null, 1).getFirst().id();

    List<SimilarAnalysis> similar = history.similarTo(target, 5).orElseThrow();

    assertThat(similar).isNotEmpty();
    assertThat(similar.getFirst().issueDescription())
        .isEqualTo("Orders API times out at peak traffic");
    assertThat(similar).extracting(SimilarAnalysis::id).doesNotContain(target);
    assertThat(similar.getFirst().score()).isBetween(AnalysisHistoryService.MIN_SIMILARITY, 1.0);
    assertThat(similar)
        .extracting(SimilarAnalysis::issueDescription)
        .doesNotContain("Login returns 500 after deploy");
  }

  @Test
  void similarTo_unknownIdIsEmptyAndLimitIsClamped() {
    AnalysisHistoryService history = poolHistory();
    String target = history.search("Checkout", null, 1).getFirst().id();

    assertThat(history.similarTo("missing", 5)).isEmpty();
    assertThat(history.similarTo(null, 5)).isEmpty();
    assertThat(history.similarTo(target, 0).orElseThrow()).hasSize(1);
  }

  @Test
  void similarTo_usesReviewNotes() {
    AnalysisHistoryService history = history(true);
    String first = save(history, "Nightly job crashed", "Unknown", null);
    String second = save(history, "Batch import stopped", "Unknown", null);
    history.recordFeedback(first, FeedbackVerdict.WRONG, "Redis eviction policy dropped locks");
    history.recordFeedback(second, FeedbackVerdict.WRONG, "Redis eviction removed the locks");

    List<SimilarAnalysis> similar = history.similarTo(first, 5).orElseThrow();

    assertThat(similar).extracting(SimilarAnalysis::id).containsExactly(second);
    assertThat(similar.getFirst().feedback()).isEqualTo(FeedbackVerdict.WRONG);
  }

  @Test
  void pastIncidentsForPrompt_includesOnlyReviewedSimilarAnalyses() {
    AnalysisHistoryService history = poolHistory();
    String orders = history.search("Orders", null, 1).getFirst().id();
    String login = history.search("Login", null, 1).getFirst().id();
    history.recordFeedback(orders, FeedbackVerdict.PARTIAL, "Pool was fine; a lock held it");
    history.recordFeedback(login, FeedbackVerdict.CORRECT, null);

    String section =
        history.pastIncidentsForPrompt(
            "Payments API times out; HikariPool connection is not available, request timed out");

    assertThat(section)
        .startsWith("PAST INCIDENTS REVIEWED BY THE TEAM")
        .contains("1. Issue (2026-11-03): Orders API times out at peak traffic")
        .contains("Root cause given: Database connection pool too small")
        .contains("Review: partly correct. Reviewer's note: Pool was fine; a lock held it")
        .doesNotContain("Checkout requests")
        .doesNotContain("Login returns 500");
  }

  @Test
  void pastIncidentsForPrompt_emptyWhenNothingFitsOrTurnedOff() {
    AnalysisHistoryService history = poolHistory();
    assertThat(history.pastIncidentsForPrompt("HikariPool connection timeout")).isEmpty();

    String orders = history.search("Orders", null, 1).getFirst().id();
    history.recordFeedback(orders, FeedbackVerdict.CORRECT, null);
    assertThat(history.pastIncidentsForPrompt("TLS certificate expired")).isEmpty();
    assertThat(history.pastIncidentsForPrompt(" ")).isEmpty();
    assertThat(history.pastIncidentsForPrompt(null)).isEmpty();

    AnalysisHistoryService off = history(false);
    String id = save(off, "Orders API times out", "HikariPool connection pool too small", null);
    off.recordFeedback(id, FeedbackVerdict.CORRECT, null);
    assertThat(off.pastIncidentsForPrompt("Orders API times out, HikariPool pool")).isEmpty();
  }

  @Test
  void pastIncidentsForPrompt_clipsLongText() {
    AnalysisHistoryService history = history(true);
    String id = save(history, "Kafka consumer lag grows", "lag " + "x ".repeat(600), null);
    history.recordFeedback(id, FeedbackVerdict.CORRECT, null);

    String section = history.pastIncidentsForPrompt("Kafka consumer lag keeps growing");

    assertThat(section).contains("…").hasSizeLessThan(1200);
  }
}
