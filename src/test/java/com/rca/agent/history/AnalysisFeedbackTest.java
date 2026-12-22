package com.rca.agent.history;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rca.agent.config.RcaProperties.HistoryProperties;
import com.rca.agent.model.RcaRequest;
import com.rca.agent.model.RcaResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AnalysisFeedbackTest {

  private static final Instant NOW = Instant.parse("2026-12-13T09:30:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

  @TempDir Path tempDir;

  private static AnalysisHistoryService history(String dir) {
    HistoryProperties p = new HistoryProperties();
    p.setDir(dir);
    p.setMaxEntries(50);
    return new AnalysisHistoryService(p, CLOCK);
  }

  private static String save(AnalysisHistoryService history, String description, String severity) {
    RcaRequest request = new RcaRequest(description, null, null, "/repo", "main", null);
    RcaResponse response =
        new RcaResponse(
            "cause of " + description,
            severity,
            List.of(),
            List.of(),
            List.of(),
            List.of("fix it"),
            NOW);
    return history.save(request, response, "api").analysisId();
  }

  @Test
  void recordFeedback_storesVerdictNoteAndTime() {
    AnalysisHistoryService history = history(null);
    String id = save(history, "NPE on login", "HIGH");

    AnalysisRecord updated =
        history.recordFeedback(id, FeedbackVerdict.WRONG, "  It was the cache  ").orElseThrow();

    assertThat(updated.feedback().verdict()).isEqualTo(FeedbackVerdict.WRONG);
    assertThat(updated.feedback().note()).isEqualTo("It was the cache");
    assertThat(updated.feedback().reviewedAt()).isEqualTo(NOW);
    assertThat(history.find(id).orElseThrow().feedback()).isEqualTo(updated.feedback());
    assertThat(history.search(null, null, 10).getFirst().feedback())
        .isEqualTo(FeedbackVerdict.WRONG);
  }

  @Test
  void recordFeedback_replacesEarlierReviewAndKeepsOrder() {
    AnalysisHistoryService history = history(null);
    String first = save(history, "one", "LOW");
    save(history, "two", "LOW");

    history.recordFeedback(first, FeedbackVerdict.WRONG, "nope");
    AnalysisRecord updated = history.recordFeedback(first, FeedbackVerdict.CORRECT, " ").get();

    assertThat(updated.feedback().verdict()).isEqualTo(FeedbackVerdict.CORRECT);
    assertThat(updated.feedback().note()).isNull();
    assertThat(history.search(null, null, 10))
        .extracting(AnalysisSummary::issueDescription)
        .containsExactly("two", "one");
  }

  @Test
  void recordFeedback_masksTokensInNote() {
    AnalysisHistoryService history = history(null);
    String id = save(history, "push fails", "LOW");

    AnalysisRecord updated =
        history
            .recordFeedback(id, FeedbackVerdict.PARTIAL, "token ghp_abcdefghijklmnop1234 expired")
            .orElseThrow();

    assertThat(updated.feedback().note()).isEqualTo("token [REDACTED:github-token] expired");
  }

  @Test
  void recordFeedback_unknownIdIsEmptyAndMissingVerdictIsRejected() {
    AnalysisHistoryService history = history(null);
    String id = save(history, "x", "LOW");

    assertThat(history.recordFeedback("missing", FeedbackVerdict.CORRECT, null)).isEmpty();
    assertThat(history.recordFeedback(null, FeedbackVerdict.CORRECT, null)).isEmpty();
    assertThatThrownBy(() -> history.recordFeedback(id, null, null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void clearFeedback_removesReview() {
    AnalysisHistoryService history = history(null);
    String id = save(history, "x", "LOW");
    history.recordFeedback(id, FeedbackVerdict.CORRECT, null);

    assertThat(history.clearFeedback(id).orElseThrow().feedback()).isNull();
    assertThat(history.clearFeedback("missing")).isEmpty();
  }

  @Test
  void feedback_isWrittenToDiskAndReloaded() throws Exception {
    AnalysisHistoryService writer = history(tempDir.toString());
    String id = save(writer, "disk full", "CRITICAL");
    writer.recordFeedback(id, FeedbackVerdict.PARTIAL, "logs rotated too late");

    assertThat(Files.readString(tempDir.resolve(id + ".json"))).contains("PARTIAL");

    AnalysisRecord reloaded = history(tempDir.toString()).find(id).orElseThrow();
    assertThat(reloaded.feedback().verdict()).isEqualTo(FeedbackVerdict.PARTIAL);
    assertThat(reloaded.feedback().note()).isEqualTo("logs rotated too late");
    assertThat(reloaded.feedback().reviewedAt()).isEqualTo(NOW);
  }

  @Test
  void recordsSavedBeforeReviewsExisted_loadWithoutFeedback() throws Exception {
    String legacy =
        "{\"id\":\"old\",\"source\":\"api\",\"createdAt\":\"2026-12-01T00:00:00Z\","
            + "\"issueDescription\":\"legacy\",\"result\":{\"rootCause\":\"r\"}}";
    Files.writeString(tempDir.resolve("old.json"), legacy);

    AnalysisRecord record = history(tempDir.toString()).find("old").orElseThrow();

    assertThat(record.feedback()).isNull();
  }

  @Test
  void search_filtersByFeedback() {
    AnalysisHistoryService history = history(null);
    String right = save(history, "right", "LOW");
    String wrong = save(history, "wrong", "LOW");
    save(history, "unreviewed", "LOW");
    history.recordFeedback(right, FeedbackVerdict.CORRECT, null);
    history.recordFeedback(wrong, FeedbackVerdict.WRONG, null);

    assertThat(history.search(null, null, "Wrong", 10))
        .extracting(AnalysisSummary::issueDescription)
        .containsExactly("wrong");
    assertThat(history.search(null, null, "none", 10))
        .extracting(AnalysisSummary::issueDescription)
        .containsExactly("unreviewed");
    assertThat(history.search(null, null, "reviewed", 10))
        .extracting(AnalysisSummary::issueDescription)
        .containsExactly("wrong", "right");
    assertThat(history.search(null, null, " ", 10)).hasSize(3);
    assertThatThrownBy(() -> history.search(null, null, "maybe", 10))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("maybe");
  }

  @Test
  void feedbackStats_countsVerdictsAndAccuracy() {
    AnalysisHistoryService history = history(null);
    assertThat(history.feedbackStats()).isEqualTo(new FeedbackStats(0, 0, 0, 0, 0, null));

    String a = save(history, "a", "LOW");
    String b = save(history, "b", "LOW");
    String c = save(history, "c", "LOW");
    String d = save(history, "d", "LOW");
    save(history, "e", "LOW");
    history.recordFeedback(a, FeedbackVerdict.CORRECT, null);
    history.recordFeedback(b, FeedbackVerdict.CORRECT, null);
    history.recordFeedback(c, FeedbackVerdict.PARTIAL, null);
    history.recordFeedback(d, FeedbackVerdict.WRONG, null);

    FeedbackStats stats = history.feedbackStats();
    assertThat(stats.total()).isEqualTo(5);
    assertThat(stats.reviewed()).isEqualTo(4);
    assertThat(stats.correct()).isEqualTo(2);
    assertThat(stats.partial()).isEqualTo(1);
    assertThat(stats.wrong()).isEqualTo(1);
    assertThat(stats.accuracy()).isEqualTo(0.625);
  }

  @Test
  void verdict_parsesAnyCaseAndRejectsUnknown() {
    assertThat(FeedbackVerdict.parse(" partial ")).isEqualTo(FeedbackVerdict.PARTIAL);
    assertThatThrownBy(() -> FeedbackVerdict.parse("maybe"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> FeedbackVerdict.parse(" "))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> FeedbackVerdict.parse(null))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
