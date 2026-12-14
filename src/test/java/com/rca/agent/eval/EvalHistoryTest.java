package com.rca.agent.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EvalHistoryTest {

  private static final Instant T0 = Instant.parse("2026-12-13T10:00:00Z");

  private static EvalCaseResult result(String id, double score) {
    return new EvalCaseResult(
        id, "Title " + id, score >= 0.7, score, true, List.of(), List.of(), "HIGH", "x", null, 5);
  }

  private static EvalReport report(String provider, int minutes, EvalCaseResult... results) {
    List<EvalCaseResult> list = List.of(results);
    return new EvalReport(
            provider,
            T0.plusSeconds(60L * minutes),
            0.7,
            list.size(),
            (int) list.stream().filter(EvalCaseResult::passed).count(),
            list.stream().mapToDouble(EvalCaseResult::score).average().orElse(0),
            list)
        .withRun(UUID.randomUUID().toString(), null);
  }

  @Test
  void compare_findsNewFailuresPassesAndDrops() {
    EvalReport before =
        report(
            "openai",
            0,
            result("a", 0.9),
            result("b", 0.5),
            result("c", 0.8),
            result("d", 0.75),
            result("gone", 1.0));
    EvalReport now =
        report(
            "openai",
            5,
            result("a", 0.4),
            result("b", 0.9),
            result("c", 0.72),
            result("d", 0.6),
            result("new", 0.1));

    EvalComparison c = EvalHistory.compare(before, now);

    assertThat(c.previousRunId()).isEqualTo(before.id());
    assertThat(c.comparedCases()).isEqualTo(4);
    assertThat(c.passedBefore()).isEqualTo(3);
    assertThat(c.passedNow()).isEqualTo(2);
    assertThat(c.averageScoreBefore()).isEqualTo(0.738);
    assertThat(c.averageScoreNow()).isEqualTo(0.655);
    assertThat(c.newlyFailing()).containsExactly("a", "d");
    assertThat(c.newlyPassing()).containsExactly("b");
    assertThat(c.biggestDrops())
        .extracting(EvalComparison.ScoreChange::id)
        .containsExactly("a", "d");
  }

  @Test
  void compare_withNoCaseInCommon_isNull() {
    assertThat(
            EvalHistory.compare(
                report("openai", 0, result("a", 1)), report("openai", 1, result("b", 1))))
        .isNull();
  }

  @Test
  void compareWithPrevious_usesLatestRunOfTheSameProvider() {
    EvalHistory history = new EvalHistory(null);
    EvalReport older = report("openai", 0, result("a", 0.9));
    EvalReport latest = report("openai", 10, result("a", 0.8));
    EvalReport otherProvider = report("bedrock", 20, result("a", 0.1));
    history.save(latest);
    history.save(older);
    history.save(otherProvider);

    EvalComparison c = history.compareWithPrevious(report("openai", 30, result("a", 0.2)));

    assertThat(c.previousRunId()).isEqualTo(latest.id());
    assertThat(new EvalHistory(null).compareWithPrevious(latest)).isNull();
    assertThat(history.list())
        .extracting(EvalReport::id)
        .containsExactly(otherProvider.id(), latest.id(), older.id());
  }

  @Test
  void keepsOnlyTheLatestRuns() {
    EvalHistory history = new EvalHistory(null);
    EvalReport first = report("p", 0, result("a", 1));
    history.save(first);
    for (int i = 1; i <= EvalHistory.MAX_RUNS; i++) history.save(report("p", i, result("a", 1)));

    assertThat(history.list()).hasSize(EvalHistory.MAX_RUNS);
    assertThat(history.find(first.id())).isEmpty();
  }

  @Test
  void savedRuns_areReadBackFromDisk(@TempDir Path dir) throws Exception {
    EvalHistory history = new EvalHistory(dir.toString());
    EvalReport run = report("openai", 0, result("a", 0.9));
    EvalReport second =
        report("openai", 1, result("a", 0.3))
            .withRun(
                UUID.randomUUID().toString(),
                EvalHistory.compare(run, report("openai", 1, result("a", 0.3))));
    history.save(run);
    history.save(second);
    Files.writeString(dir.resolve(UUID.randomUUID() + ".json"), "not json");
    Files.writeString(dir.resolve("notes.json"), "{}");

    EvalHistory reloaded = new EvalHistory(dir.toString());

    assertThat(reloaded.list()).extracting(EvalReport::id).containsExactly(second.id(), run.id());
    EvalReport back = reloaded.find(second.id()).orElseThrow();
    assertThat(back.startedAt()).isEqualTo(second.startedAt());
    assertThat(back.results()).isEqualTo(second.results());
    assertThat(back.comparison().newlyFailing()).containsExactly("a");
    assertThat(Files.list(dir).filter(p -> p.toString().endsWith(".tmp"))).isEmpty();
  }

  @Test
  void runsPastTheLimit_stayOnDiskAndCanStillBeFound(@TempDir Path dir) {
    EvalHistory history = new EvalHistory(dir.toString());
    EvalReport first = report("p", 0, result("a", 1));
    history.save(first);
    for (int i = 1; i <= EvalHistory.MAX_RUNS + 5; i++)
      history.save(report("p", i, result("a", 1)));

    assertThat(history.list()).hasSize(EvalHistory.MAX_RUNS).doesNotContain(first);
    assertThat(history.find(first.id())).map(EvalReport::id).contains(first.id());

    EvalHistory reloaded = new EvalHistory(dir.toString());
    assertThat(reloaded.list()).hasSize(EvalHistory.MAX_RUNS);
    assertThat(reloaded.list().get(0).startedAt()).isEqualTo(history.list().get(0).startedAt());
    assertThat(reloaded.find(first.id())).isPresent();
  }

  @Test
  void find_ignoresIdsThatAreNotRunIds() {
    EvalHistory history = new EvalHistory(null);
    assertThat(history.find("../etc/passwd")).isEmpty();
    assertThat(history.find(null)).isEmpty();
  }
}
