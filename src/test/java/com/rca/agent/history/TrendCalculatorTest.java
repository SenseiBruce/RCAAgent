package com.rca.agent.history;

import static org.assertj.core.api.Assertions.assertThat;

import com.rca.agent.model.RcaResponse;
import com.rca.agent.model.RcaResponse.CodeSnippet;
import com.rca.agent.model.RcaResponse.GitChange;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class TrendCalculatorTest {

  private static final Instant NOW = Instant.parse("2026-12-13T12:00:00Z");
  private static final Function<AnalysisRecord, String> TEXT =
      r -> r.issueDescription() + "\n" + (r.result() == null ? "" : r.result().rootCause());

  private static AnalysisRecord record(
      String id,
      String at,
      String source,
      String issue,
      String rootCause,
      String severity,
      List<String> snippetFiles,
      List<String> commitFiles) {
    List<CodeSnippet> snippets = new ArrayList<>();
    for (String f : snippetFiles) snippets.add(new CodeSnippet(f, 1, "x"));
    List<GitChange> commits =
        commitFiles.isEmpty()
            ? List.of()
            : List.of(new GitChange("abc", "dev", "change", Instant.parse(at), commitFiles));
    RcaResponse result =
        new RcaResponse(
            rootCause, severity, List.of(), snippets, commits, List.of(), Instant.parse(at));
    return new AnalysisRecord(id, source, Instant.parse(at), issue, null, null, result);
  }

  private static List<AnalysisRecord> sample() {
    return List.of(
        record(
            "a",
            "2026-12-13T09:00:00Z",
            "alertmanager",
            "Connection pool exhausted in checkout service",
            "HikariCP pool exhausted by slow queries",
            "HIGH",
            List.of("src/main/java/com/acme/CheckoutRepository.java"),
            List.of("./src/main/resources/application.yml")),
        record(
            "b",
            "2026-12-12T15:00:00Z",
            "api",
            "Checkout times out, connection pool exhausted",
            "Hikari connection pool exhausted while queries hang",
            "critical",
            List.of("src\\main\\java\\com\\acme\\CheckoutRepository.java"),
            List.of()),
        record(
            "c",
            "2026-12-12T08:00:00Z",
            "sentry",
            "NullPointerException on login",
            "User lookup returns null after cache change",
            "MEDIUM",
            List.of("src/main/java/com/acme/UserService.java"),
            List.of("src/main/resources/application.yml")),
        record(
            "d",
            "2026-12-10T08:00:00Z",
            "api",
            "Disk full on worker nodes",
            "Log rotation stopped",
            null,
            List.of(),
            List.of()),
        record(
            "old",
            "2026-11-01T08:00:00Z",
            "api",
            "Connection pool exhausted in checkout service",
            "HikariCP pool exhausted",
            "HIGH",
            List.of("src/main/java/com/acme/CheckoutRepository.java"),
            List.of()));
  }

  @Test
  void countsPerDaySeverityAndSourceInsideTheWindow() {
    IncidentTrends trends = TrendCalculator.compute(sample(), NOW, 7, ZoneOffset.UTC, TEXT);

    assertThat(trends.days()).isEqualTo(7);
    assertThat(trends.from()).isEqualTo(Instant.parse("2026-12-07T00:00:00Z"));
    assertThat(trends.to()).isEqualTo(Instant.parse("2026-12-14T00:00:00Z"));
    assertThat(trends.zone()).isEqualTo("Z");
    assertThat(trends.total()).isEqualTo(4);
    assertThat(trends.bySeverity())
        .containsExactly(
            Map.entry("CRITICAL", 1),
            Map.entry("HIGH", 1),
            Map.entry("MEDIUM", 1),
            Map.entry("UNKNOWN", 1));
    assertThat(trends.bySource().keySet()).containsExactly("api", "alertmanager", "sentry");
    assertThat(trends.bySource()).containsEntry("api", 2);

    assertThat(trends.perDay()).hasSize(7);
    assertThat(trends.perDay().get(0).date()).isEqualTo("2026-12-07");
    assertThat(trends.perDay().get(0).total()).isZero();
    assertThat(trends.perDay().get(0).bySeverity()).containsEntry("HIGH", 0);
    IncidentTrends.DayCount yesterday = trends.perDay().get(5);
    assertThat(yesterday.date()).isEqualTo("2026-12-12");
    assertThat(yesterday.total()).isEqualTo(2);
    assertThat(yesterday.bySeverity())
        .containsEntry("CRITICAL", 1)
        .containsEntry("MEDIUM", 1)
        .containsEntry("HIGH", 0);
    assertThat(trends.perDay().get(6).total()).isEqualTo(1);
  }

  @Test
  void hotFiles_needTwoIncidentsAndNormalizePaths() {
    IncidentTrends trends = TrendCalculator.compute(sample(), NOW, 7, ZoneOffset.UTC, TEXT);

    assertThat(trends.hotFiles()).hasSize(2);
    IncidentTrends.HotFile top = trends.hotFiles().get(0);
    assertThat(top.path()).isEqualTo("src/main/java/com/acme/CheckoutRepository.java");
    assertThat(top.incidents()).isEqualTo(2);
    assertThat(top.lastSeen()).isEqualTo(Instant.parse("2026-12-13T09:00:00Z"));
    assertThat(top.analysisIds()).containsExactly("a", "b");
    assertThat(trends.hotFiles().get(1).path()).isEqualTo("src/main/resources/application.yml");
    assertThat(trends.hotFiles().get(1).analysisIds()).containsExactly("a", "c");
  }

  @Test
  void recurring_groupsIncidentsThatReadAlike() {
    IncidentTrends trends = TrendCalculator.compute(sample(), NOW, 7, ZoneOffset.UTC, TEXT);

    assertThat(trends.recurring()).hasSize(1);
    IncidentTrends.RecurringIncident group = trends.recurring().get(0);
    assertThat(group.count()).isEqualTo(2);
    assertThat(group.analysisIds()).containsExactly("a", "b");
    assertThat(group.issueDescription()).isEqualTo("Connection pool exhausted in checkout service");
    assertThat(group.severity()).isEqualTo("HIGH");
    assertThat(group.firstSeen()).isEqualTo(Instant.parse("2026-12-12T15:00:00Z"));
    assertThat(group.lastSeen()).isEqualTo(Instant.parse("2026-12-13T09:00:00Z"));

    IncidentTrends wider = TrendCalculator.compute(sample(), NOW, 90, ZoneOffset.UTC, TEXT);
    assertThat(wider.recurring().get(0).analysisIds()).containsExactly("a", "b", "old");
  }

  @Test
  void daysAreCountedInTheGivenZoneAndClamped() {
    ZoneId kolkata = ZoneId.of("Asia/Kolkata");
    IncidentTrends trends = TrendCalculator.compute(sample(), NOW, 1, kolkata, TEXT);
    assertThat(trends.from()).isEqualTo(Instant.parse("2026-12-12T18:30:00Z"));
    assertThat(trends.perDay()).hasSize(1);
    assertThat(trends.perDay().get(0).date()).isEqualTo("2026-12-13");
    assertThat(trends.total()).isEqualTo(1);

    assertThat(TrendCalculator.compute(List.of(), NOW, 0, ZoneOffset.UTC, TEXT).days())
        .isEqualTo(1);
    assertThat(TrendCalculator.compute(List.of(), NOW, 1000, ZoneOffset.UTC, TEXT).days())
        .isEqualTo(TrendCalculator.MAX_DAYS);
  }

  @Test
  void emptyHistoryAndMissingParts_areHandled() {
    AnalysisRecord noResult =
        new AnalysisRecord("x", null, Instant.parse("2026-12-13T01:00:00Z"), "", null, null, null);
    AnalysisRecord noTime = new AnalysisRecord("y", "api", null, "Something", null, null, null);
    IncidentTrends trends =
        TrendCalculator.compute(List.of(noResult, noTime), NOW, 3, ZoneOffset.UTC, TEXT);
    assertThat(trends.total()).isEqualTo(1);
    assertThat(trends.bySeverity()).containsEntry("UNKNOWN", 1);
    assertThat(trends.bySource()).containsEntry("unknown", 1);
    assertThat(trends.hotFiles()).isEmpty();
    assertThat(trends.recurring()).isEmpty();
    assertThat(TrendCalculator.filesOf(null)).isEmpty();
  }

  @Test
  void hotFiles_andRecurring_areCapped() {
    List<AnalysisRecord> many = new ArrayList<>();
    List<String> files = new ArrayList<>();
    for (int f = 0; f < TrendCalculator.MAX_HOT_FILES + 3; f++) files.add("File" + f + ".java");
    for (int i = 0; i < TrendCalculator.MAX_IDS + 2; i++) {
      many.add(
          record(
              "r" + i,
              "2026-12-13T0" + (i % 10) + ":00:00Z",
              "api",
              "Redis timeout in cart",
              "Redis timeout",
              "LOW",
              files,
              List.of()));
    }
    IncidentTrends trends = TrendCalculator.compute(many, NOW, 1, ZoneOffset.UTC, TEXT);
    assertThat(trends.hotFiles()).hasSize(TrendCalculator.MAX_HOT_FILES);
    assertThat(trends.hotFiles().get(0).analysisIds()).hasSize(TrendCalculator.MAX_IDS);
    assertThat(trends.recurring()).hasSize(1);
    assertThat(trends.recurring().get(0).count()).isEqualTo(TrendCalculator.MAX_IDS + 2);
  }
}
