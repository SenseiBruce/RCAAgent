package com.rca.agent.history;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.rca.agent.config.RcaProperties.HistoryProperties;
import com.rca.agent.model.RcaRequest;
import com.rca.agent.model.RcaResponse;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Deleting one analysis, and deleting analyses past {@code rca.history.max-age}. */
class HistoryRetentionTest {

  private static final Instant START = Instant.parse("2026-12-01T08:00:00Z");

  @TempDir Path tempDir;

  private static HistoryProperties props(String dir, Duration maxAge) {
    HistoryProperties p = new HistoryProperties();
    p.setDir(dir);
    p.setMaxEntries(100);
    p.setMaxAge(maxAge);
    return p;
  }

  private static RcaRequest request(String description) {
    return new RcaRequest(description, null, null, null, null, null);
  }

  private static RcaResponse response(String rootCause) {
    return new RcaResponse(rootCause, "LOW", List.of(), List.of(), List.of(), List.of(), START);
  }

  @Test
  void remove_deletesAnalysisAndItsFile() {
    AnalysisHistoryService history =
        new AnalysisHistoryService(props(tempDir.toString(), null), Clock.systemUTC());
    String id = history.save(request("one"), response("a"), "api").analysisId();
    String kept = history.save(request("two"), response("b"), "api").analysisId();
    assertThat(tempDir.resolve(id + ".json")).exists();

    assertThat(history.remove(id)).isTrue();

    assertThat(history.find(id)).isEmpty();
    assertThat(history.find(kept)).isPresent();
    assertThat(tempDir.resolve(id + ".json")).doesNotExist();
    HistoryProperties reload = props(tempDir.toString(), null);
    assertThat(new AnalysisHistoryService(reload, Clock.systemUTC()).size()).isEqualTo(1);
  }

  @Test
  void remove_unknownOrNullId_returnsFalse() {
    AnalysisHistoryService history =
        new AnalysisHistoryService(props(null, null), Clock.systemUTC());
    history.save(request("one"), response("a"), "api");

    assertThat(history.remove("missing")).isFalse();
    assertThat(history.remove(null)).isFalse();
    assertThat(history.size()).isEqualTo(1);
  }

  @Test
  void pruneExpired_deletesOnlyAnalysesPastMaxAge() {
    MovableClock clock = new MovableClock(START);
    AnalysisHistoryService history =
        new AnalysisHistoryService(props(tempDir.toString(), Duration.ofDays(30)), clock);
    String old = history.save(request("old"), response("a"), "api").analysisId();
    clock.advance(Duration.ofDays(20));
    String recent = history.save(request("recent"), response("b"), "api").analysisId();
    clock.advance(Duration.ofDays(11));

    assertThat(history.pruneExpired()).isEqualTo(1);

    assertThat(history.find(old)).isEmpty();
    assertThat(history.find(recent)).isPresent();
    assertThat(tempDir.resolve(old + ".json")).doesNotExist();
    assertThat(history.pruneExpired()).isZero();
  }

  @Test
  void save_dropsAnalysesPastMaxAge() {
    MovableClock clock = new MovableClock(START);
    AnalysisHistoryService history =
        new AnalysisHistoryService(props(null, Duration.ofHours(1)), clock);
    String old = history.save(request("old"), response("a"), "api").analysisId();
    clock.advance(Duration.ofHours(2));

    String fresh = history.save(request("new"), response("b"), "api").analysisId();

    assertThat(history.find(old)).isEmpty();
    assertThat(history.find(fresh)).isPresent();
  }

  @Test
  void startup_dropsSavedAnalysesPastMaxAge() {
    MovableClock clock = new MovableClock(START);
    AnalysisHistoryService writer =
        new AnalysisHistoryService(props(tempDir.toString(), null), clock);
    String old = writer.save(request("old"), response("a"), "api").analysisId();
    clock.advance(Duration.ofDays(10));
    String recent = writer.save(request("recent"), response("b"), "api").analysisId();

    AnalysisHistoryService reloaded =
        new AnalysisHistoryService(props(tempDir.toString(), Duration.ofDays(7)), clock);

    assertThat(reloaded.find(old)).isEmpty();
    assertThat(reloaded.find(recent)).isPresent();
    assertThat(tempDir.resolve(old + ".json")).doesNotExist();
  }

  @Test
  void zeroOrNegativeMaxAge_keepsEverything() {
    for (Duration age : new Duration[] {Duration.ZERO, Duration.ofDays(-1), null}) {
      MovableClock clock = new MovableClock(START);
      AnalysisHistoryService history = new AnalysisHistoryService(props(null, age), clock);
      String id = history.save(request("old"), response("a"), "api").analysisId();
      clock.advance(Duration.ofDays(3650));

      assertThat(history.pruneExpired()).isZero();
      assertThat(history.find(id)).isPresent();
    }
  }

  @Test
  void defaultMaxAge_isZero() {
    assertThat(new HistoryProperties().getMaxAge()).isEqualTo(Duration.ZERO);
  }

  @Test
  void job_prunesHistory() {
    AnalysisHistoryService history = mock(AnalysisHistoryService.class);

    new HistoryRetentionJob(history).pruneExpired();

    verify(history).pruneExpired();
  }

  /** A clock the test moves forward by hand. */
  private static final class MovableClock extends Clock {
    private Instant now;

    MovableClock(Instant now) {
      this.now = now;
    }

    void advance(Duration by) {
      now = now.plus(by);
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
}
