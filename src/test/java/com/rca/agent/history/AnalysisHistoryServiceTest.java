package com.rca.agent.history;

import static org.assertj.core.api.Assertions.assertThat;

import com.rca.agent.config.RcaProperties.HistoryProperties;
import com.rca.agent.model.RcaRequest;
import com.rca.agent.model.RcaResponse;
import com.rca.agent.model.RcaResponse.CodeSnippet;
import com.rca.agent.model.RcaResponse.GitChange;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AnalysisHistoryServiceTest {

  @TempDir Path tempDir;

  private static HistoryProperties props(String dir, int max) {
    HistoryProperties p = new HistoryProperties();
    p.setDir(dir);
    p.setMaxEntries(max);
    return p;
  }

  private static RcaRequest request(String description) {
    return new RcaRequest(description, null, "secret log line", "/repo", "main", null);
  }

  private static RcaResponse response(String rootCause, String severity) {
    return new RcaResponse(
        rootCause,
        severity,
        List.of("evidence"),
        List.of(new CodeSnippet("UserService.java", 42, "  user.getName()")),
        List.of(
            new GitChange(
                "abcd1234",
                "dev",
                "change login",
                Instant.parse("2026-12-01T10:00:00Z"),
                List.of("UserService.java"))),
        List.of("Add a null check"),
        Instant.parse("2026-12-01T11:00:00Z"));
  }

  @Test
  void save_assignsIdAndStoresRequestDetails() {
    AnalysisHistoryService history = new AnalysisHistoryService(props(null, 10), Clock.systemUTC());

    RcaResponse saved = history.save(request("NPE on login"), response("Null user", "HIGH"), "api");

    assertThat(saved.analysisId()).isNotBlank();
    AnalysisRecord record = history.find(saved.analysisId()).orElseThrow();
    assertThat(record.source()).isEqualTo("api");
    assertThat(record.issueDescription()).isEqualTo("NPE on login");
    assertThat(record.repoPath()).isEqualTo("/repo");
    assertThat(record.branch()).isEqualTo("main");
    assertThat(record.result().rootCause()).isEqualTo("Null user");
    assertThat(record.result().analysisId()).isEqualTo(saved.analysisId());
  }

  @Test
  void save_blankSource_defaultsToApi() {
    AnalysisHistoryService history = new AnalysisHistoryService(props(null, 10), Clock.systemUTC());

    RcaResponse saved = history.save(request("x"), response("y", "LOW"), " ");

    assertThat(history.find(saved.analysisId()).orElseThrow().source()).isEqualTo("api");
  }

  @Test
  void save_whenDisabled_returnsResponseUnchanged() {
    HistoryProperties p = props(null, 10);
    p.setEnabled(false);
    AnalysisHistoryService history = new AnalysisHistoryService(p, Clock.systemUTC());

    RcaResponse original = response("y", "LOW");
    RcaResponse saved = history.save(request("x"), original, "api");

    assertThat(saved).isSameAs(original);
    assertThat(history.isEnabled()).isFalse();
    assertThat(history.size()).isZero();
  }

  @Test
  void save_nullResponse_returnsNull() {
    AnalysisHistoryService history = new AnalysisHistoryService(props(null, 10), Clock.systemUTC());

    assertThat(history.save(request("x"), null, "api")).isNull();
    assertThat(history.size()).isZero();
  }

  @Test
  void search_returnsNewestFirstAndFilters() {
    AnalysisHistoryService history = new AnalysisHistoryService(props(null, 10), Clock.systemUTC());
    history.save(request("Login fails with NPE"), response("Null user", "HIGH"), "api");
    history.save(request("Slow checkout"), response("Missing DB index", "MEDIUM"), "chat");
    history.save(request("Timeouts"), response("Pool exhausted, null config", "HIGH"), "api");

    List<AnalysisSummary> all = history.search(null, null, 20);
    assertThat(all)
        .extracting(AnalysisSummary::issueDescription)
        .containsExactly("Timeouts", "Slow checkout", "Login fails with NPE");

    assertThat(history.search("NULL", null, 20))
        .extracting(AnalysisSummary::issueDescription)
        .containsExactly("Timeouts", "Login fails with NPE");

    assertThat(history.search(null, "medium", 20))
        .extracting(AnalysisSummary::source)
        .containsExactly("chat");

    assertThat(history.search("checkout", "HIGH", 20)).isEmpty();
    assertThat(history.search("", "", 1)).hasSize(1);
  }

  @Test
  void search_clampsLimit() {
    AnalysisHistoryService history =
        new AnalysisHistoryService(props(null, 500), Clock.systemUTC());
    for (int i = 0; i < 120; i++) {
      history.save(request("issue " + i), response("cause", "LOW"), "api");
    }

    assertThat(history.search(null, null, 0)).hasSize(1);
    assertThat(history.search(null, null, 1000)).hasSize(AnalysisHistoryService.MAX_LIMIT);
  }

  @Test
  void summary_shortensLongText() {
    AnalysisHistoryService history = new AnalysisHistoryService(props(null, 10), Clock.systemUTC());
    String longText = "a".repeat(500);
    history.save(request(longText), response(longText, "LOW"), "api");

    AnalysisSummary summary = history.search(null, null, 1).getFirst();
    assertThat(summary.issueDescription()).hasSize(AnalysisSummary.PREVIEW_LENGTH).endsWith("…");
    assertThat(summary.rootCause()).hasSize(AnalysisSummary.PREVIEW_LENGTH);
  }

  @Test
  void save_dropsOldestBeyondMaxEntries() {
    AnalysisHistoryService history =
        new AnalysisHistoryService(props(tempDir.toString(), 2), Clock.systemUTC());
    RcaResponse first = history.save(request("one"), response("a", "LOW"), "api");
    history.save(request("two"), response("b", "LOW"), "api");
    history.save(request("three"), response("c", "LOW"), "api");

    assertThat(history.size()).isEqualTo(2);
    assertThat(history.find(first.analysisId())).isEmpty();
    assertThat(tempDir.resolve(first.analysisId() + ".json")).doesNotExist();
  }

  @Test
  void persistedHistory_isReloadedOnStartup() throws Exception {
    Clock clock = Clock.fixed(Instant.parse("2026-12-13T08:00:00Z"), ZoneOffset.UTC);
    AnalysisHistoryService first = new AnalysisHistoryService(props(tempDir.toString(), 10), clock);
    RcaResponse saved = first.save(request("NPE on login"), response("Null user", "HIGH"), "chat");

    String json = Files.readString(tempDir.resolve(saved.analysisId() + ".json"));
    assertThat(json).doesNotContain("secret log line");

    AnalysisHistoryService reloaded =
        new AnalysisHistoryService(props(tempDir.toString(), 10), Clock.systemUTC());
    AnalysisRecord record = reloaded.find(saved.analysisId()).orElseThrow();
    assertThat(record.createdAt()).isEqualTo(Instant.parse("2026-12-13T08:00:00Z"));
    assertThat(record.source()).isEqualTo("chat");
    assertThat(record.result().rootCause()).isEqualTo("Null user");
    assertThat(record.result().codeSnippets()).hasSize(1);
    assertThat(record.result().relatedCommits().getFirst().timestamp())
        .isEqualTo(Instant.parse("2026-12-01T10:00:00Z"));
    assertThat(record.result().analysisId()).isEqualTo(saved.analysisId());
  }

  @Test
  void reload_skipsUnreadableFilesAndKeepsNewest() throws Exception {
    Files.writeString(tempDir.resolve("broken.json"), "{not json");
    Files.writeString(tempDir.resolve("notes.txt"), "ignored");
    AnalysisHistoryService writer =
        new AnalysisHistoryService(props(tempDir.toString(), 10), Clock.systemUTC());
    writer.save(request("one"), response("a", "LOW"), "api");
    writer.save(request("two"), response("b", "LOW"), "api");
    writer.save(request("three"), response("c", "LOW"), "api");

    AnalysisHistoryService reloaded =
        new AnalysisHistoryService(props(tempDir.toString(), 2), Clock.systemUTC());

    assertThat(reloaded.size()).isEqualTo(2);
    assertThat(reloaded.search(null, null, 10))
        .extracting(AnalysisSummary::issueDescription)
        .containsExactly("three", "two");
    try (Stream<Path> files = Files.list(tempDir)) {
      assertThat(files.filter(f -> f.toString().endsWith(".tmp"))).isEmpty();
    }
  }

  @Test
  void missingDirectory_isCreatedOnFirstSave() {
    Path dir = tempDir.resolve("nested/history");
    AnalysisHistoryService history =
        new AnalysisHistoryService(props(dir.toString(), 10), Clock.systemUTC());

    RcaResponse saved = history.save(request("x"), response("y", "LOW"), "api");

    assertThat(dir.resolve(saved.analysisId() + ".json")).exists();
  }

  @Test
  void unwritableDirectory_keepsAnalysisInMemory() throws Exception {
    Path notADir = tempDir.resolve("file-not-dir");
    Files.writeString(notADir, "x");
    AnalysisHistoryService history =
        new AnalysisHistoryService(props(notADir.toString(), 10), Clock.systemUTC());

    RcaResponse saved = history.save(request("x"), response("y", "LOW"), "api");

    assertThat(history.find(saved.analysisId())).isPresent();
    assertThat(Files.readString(notADir)).isEqualTo("x");
  }

  @Test
  void save_masksTokensAndUrlCredentials() {
    AnalysisHistoryService history = new AnalysisHistoryService(props(null, 10), Clock.systemUTC());

    RcaResponse saved = history.save(requestWithTokens(), response("y", "LOW"), "api");
    AnalysisRecord record = history.find(saved.analysisId()).orElseThrow();

    assertThat(record.issueDescription())
        .isEqualTo("Push fails with [REDACTED:github-token] and [REDACTED:github-token]")
        .doesNotContain("abcdefgh");
    assertThat(record.repoPath())
        .isEqualTo("https://[REDACTED:url-credentials]@github.com/acme/shop.git");
    assertThat(history.mask("ghp_short123 and /local/repo"))
        .isEqualTo("ghp_******** and /local/repo");
    assertThat(history.mask(null)).isNull();
  }

  @Test
  void save_masksSecretsInIssueAndResultButReturnsResultUnmasked() {
    AnalysisHistoryService history = new AnalysisHistoryService(props(null, 10), Clock.systemUTC());
    RcaResponse result =
        new RcaResponse(
            "Pool exhausted: jdbc:postgresql://app:Pa55word@db/shop",
            "HIGH",
            List.of("ERROR login failed password=hunter2", "AKIAIOSFODNN7EXAMPLE denied"),
            List.of(new CodeSnippet("Db.java", 7, "String password = \"x\";")),
            List.of(),
            List.of("Rotate the leaked key sk-proj-abcdefghijklmnopqrstuvwx"),
            Instant.parse("2026-12-01T11:00:00Z"));

    RcaResponse saved =
        history.save(request("Checkout down, api_key=abc123XYZ in the logs"), result, "chat");
    RcaResponse stored = history.find(saved.analysisId()).orElseThrow().result();

    assertThat(history.find(saved.analysisId()).orElseThrow().issueDescription())
        .isEqualTo("Checkout down, api_key=[REDACTED:secret] in the logs");
    assertThat(stored.rootCause())
        .isEqualTo("Pool exhausted: jdbc:postgresql://[REDACTED:url-credentials]@db/shop");
    assertThat(stored.evidenceFromLogs())
        .containsExactly(
            "ERROR login failed password=[REDACTED:secret]", "[REDACTED:aws-key] denied");
    assertThat(stored.recommendations())
        .containsExactly("Rotate the leaked key [REDACTED:api-key]");
    assertThat(stored.codeSnippets().getFirst().snippet()).isEqualTo("String password = \"x\";");
    assertThat(stored.analysisId()).isEqualTo(saved.analysisId());
    assertThat(saved.rootCause()).contains("Pa55word");
    assertThat(saved.evidenceFromLogs()).contains("ERROR login failed password=hunter2");
  }

  @Test
  void save_withRedactionOff_masksOnlyTokensAndUrlCredentials() {
    AnalysisHistoryService history =
        new AnalysisHistoryService(props(null, 10), Clock.systemUTC(), false);

    RcaResponse saved =
        history.save(requestWithTokens(), response("password=hunter2", "LOW"), "api");
    AnalysisRecord record = history.find(saved.analysisId()).orElseThrow();

    assertThat(record.issueDescription())
        .isEqualTo("Push fails with ghp_******** and github_pat_********");
    assertThat(record.repoPath()).isEqualTo("https://***@github.com/acme/shop.git");
    assertThat(record.result().rootCause()).isEqualTo("password=hunter2");
    assertThat(AnalysisHistoryService.redact(null)).isNull();
    assertThat(AnalysisHistoryService.redact("/local/repo")).isEqualTo("/local/repo");
  }

  private static RcaRequest requestWithTokens() {
    return new RcaRequest(
        "Push fails with ghp_abcdefghijklmnop1234 and github_pat_11ABCDEFG0123456789_xyz",
        null,
        null,
        "https://x-access-token:ghs_secretsecret@github.com/acme/shop.git",
        "main",
        null);
  }

  @Test
  void find_unknownOrNullId_isEmpty() {
    AnalysisHistoryService history = new AnalysisHistoryService(props(null, 10), Clock.systemUTC());

    assertThat(history.find("nope")).isEmpty();
    assertThat(history.find(null)).isEmpty();
  }

  @Test
  void trends_coverSavedAnalyses() {
    Clock clock = Clock.fixed(Instant.parse("2026-12-13T08:00:00Z"), ZoneOffset.UTC);
    AnalysisHistoryService history = new AnalysisHistoryService(props(null, 10), clock);
    history.save(request("Pool exhausted"), response("Hikari pool exhausted", "HIGH"), "api");
    history.save(request("Pool exhausted again"), response("Hikari pool exhausted", "HIGH"), "api");

    IncidentTrends trends = history.trends(7, ZoneOffset.UTC);

    assertThat(trends.total()).isEqualTo(2);
    assertThat(trends.bySeverity()).containsEntry("HIGH", 2);
    assertThat(trends.perDay().get(6).total()).isEqualTo(2);
    assertThat(trends.recurring()).hasSize(1);
  }
}
