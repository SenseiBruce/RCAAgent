package com.rca.agent.history;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rca.agent.config.RcaProperties.HistoryProperties;
import com.rca.agent.model.RcaRequest;
import com.rca.agent.model.RcaResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class HistoryExportTest {

  /** A clock the test moves forward by hand. */
  private static final class StepClock extends Clock {
    private Instant now = Instant.parse("2026-12-01T10:00:00Z");

    void advance(Duration step) {
      now = now.plus(step);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  private final StepClock clock = new StepClock();
  private AnalysisHistoryService history;

  @BeforeEach
  void setUp() {
    history = new AnalysisHistoryService(new HistoryProperties(), clock);
  }

  private String save(String issue, String rootCause, String severity) {
    RcaResponse response =
        new RcaResponse(rootCause, severity, List.of(), List.of(), List.of(), List.of(), null);
    return history
        .save(new RcaRequest(issue, null, null, null, null, null), response, "api")
        .analysisId();
  }

  @Test
  void export_newestFirst_inFull() {
    save("Checkout slow", "Missing index", "LOW");
    clock.advance(Duration.ofHours(1));
    String newest = save("Login fails", "Null user", "HIGH");

    List<AnalysisRecord> rows = history.export(null, null, null, null, 1000);

    assertThat(rows)
        .extracting(AnalysisRecord::issueDescription)
        .containsExactly("Login fails", "Checkout slow");
    assertThat(rows.get(0).id()).isEqualTo(newest);
    assertThat(rows.get(0).result().rootCause()).isEqualTo("Null user");
  }

  @Test
  void export_days_keepsOnlyRecentAnalyses() {
    save("Old outage", "Disk full", "HIGH");
    clock.advance(Duration.ofDays(10));
    save("New outage", "Bad deploy", "HIGH");
    clock.advance(Duration.ofDays(1));

    assertThat(history.export(null, null, null, 7, 1000))
        .extracting(AnalysisRecord::issueDescription)
        .containsExactly("New outage");
    assertThat(history.export(null, null, null, 30, 1000)).hasSize(2);
  }

  @Test
  void export_filtersLikeTheList() {
    String reviewed = save("Login fails", "Null user", "HIGH");
    save("Checkout slow", "Missing index", "LOW");
    save("Login slow", "Cold cache", "LOW");
    history.recordFeedback(reviewed, FeedbackVerdict.WRONG, null);

    assertThat(history.export("login", null, null, null, 1000)).hasSize(2);
    assertThat(history.export(null, "low", null, null, 1000)).hasSize(2);
    assertThat(history.export(null, null, "wrong", null, 1000))
        .extracting(AnalysisRecord::id)
        .containsExactly(reviewed);
    assertThat(history.export("login", "low", "none", null, 1000))
        .extracting(AnalysisRecord::issueDescription)
        .containsExactly("Login slow");
  }

  @Test
  void export_limit_isClamped() {
    save("a", "x", "LOW");
    save("b", "x", "LOW");

    assertThat(history.export(null, null, null, null, 1)).hasSize(1);
    assertThat(history.export(null, null, null, null, 0)).hasSize(1);
    assertThat(history.export(null, null, null, null, 50_000)).hasSize(2);
  }

  @Test
  void export_badDaysOrFeedback_isRejected() {
    assertThatThrownBy(() -> history.export(null, null, null, 0, 10))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> history.export(null, null, null, 5000, 10))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> history.export(null, null, "maybe", null, 10))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
