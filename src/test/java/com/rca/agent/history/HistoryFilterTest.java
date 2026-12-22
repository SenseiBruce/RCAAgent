package com.rca.agent.history;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rca.agent.config.RcaProperties.HistoryProperties;
import com.rca.agent.model.RcaRequest;
import com.rca.agent.model.RcaResponse;
import com.rca.agent.model.RcaResponse.GitChange;
import com.rca.agent.model.RcaResponse.SuspectCommit;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class HistoryFilterTest {

  private static final Instant AT = Instant.parse("2026-12-13T10:00:00Z");

  private AnalysisHistoryService history;
  private String checkout;
  private String login;
  private String disk;

  @BeforeEach
  void setUp() {
    history = new AnalysisHistoryService(new HistoryProperties(), Clock.fixed(AT, ZoneOffset.UTC));
    checkout =
        save(
            "Checkout pool exhausted",
            "https://gitlab.com/acme/shop.git",
            "gitlab-ci",
            List.of(new SuspectCommit("1a2b3c4d", "dev", "Shrink pool", AT, List.of("pool"))),
            List.of());
    login =
        save(
            "Login fails",
            "https://github.com/acme/auth",
            "sentry",
            List.of(),
            List.of(new GitChange("9f8e7d6c", "dev", "Refactor login", AT, List.of())));
    disk = save("Disk full", null, "chat", List.of(), List.of());
  }

  private String save(
      String issue,
      String repo,
      String source,
      List<SuspectCommit> suspects,
      List<GitChange> related) {
    RcaResponse response =
        new RcaResponse(
            "cause", "HIGH", List.of(), List.of(), related, List.of(), AT, null, suspects);
    return history
        .save(new RcaRequest(issue, null, null, repo, null, null), response, source)
        .analysisId();
  }

  private List<String> ids(AnalysisFilter filter) {
    return history.search(filter, 20).stream().map(AnalysisSummary::id).toList();
  }

  private static AnalysisFilter source(String source) {
    return new AnalysisFilter(null, null, null, source, null, null);
  }

  private static AnalysisFilter repo(String repo) {
    return new AnalysisFilter(null, null, null, null, repo, null);
  }

  private static AnalysisFilter commit(String commit) {
    return new AnalysisFilter(null, null, null, null, null, commit);
  }

  @Test
  void source_matchesWhatStartedTheAnalysis() {
    assertThat(ids(source("gitlab-ci"))).containsExactly(checkout);
    assertThat(ids(source(" Sentry "))).containsExactly(login);
    assertThat(ids(source("pagerduty"))).isEmpty();
    assertThat(ids(source(""))).containsExactly(disk, login, checkout);
  }

  @Test
  void repo_matchesPartOfThePathOrUrl() {
    assertThat(ids(repo("acme/shop"))).containsExactly(checkout);
    assertThat(ids(repo("https://GitLab.com/acme/shop.git/"))).containsExactly(checkout);
    assertThat(ids(repo("acme/auth.git"))).containsExactly(login);
    assertThat(ids(repo("acme"))).containsExactly(login, checkout);
    assertThat(ids(repo("other/repo"))).isEmpty();
    assertThat(ids(repo(" / "))).containsExactly(disk, login, checkout);
  }

  @Test
  void commit_findsTheIncidentsAChangeWasBlamedFor() {
    assertThat(ids(commit("1a2b3c4d"))).containsExactly(checkout);
    assertThat(ids(commit("1A2B"))).containsExactly(checkout);
    assertThat(ids(commit("1a2b3c4d5e6f7a8b9c0d1e2f3a4b5c6d7e8f9a0b"))).containsExactly(checkout);
    assertThat(ids(commit("9f8e7d6c"))).containsExactly(login);
    assertThat(ids(commit("ffff"))).isEmpty();
    assertThat(ids(commit(null))).hasSize(3);
  }

  @Test
  void commit_mustLookLikeAHash() {
    for (String bad : List.of("abc", "xyz123", "1a2b-3c4d", "a".repeat(41))) {
      assertThatThrownBy(() -> commit(bad))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("commit");
    }
  }

  @Test
  void filters_combine_andApplyToExportToo() {
    AnalysisFilter gitlabShop =
        new AnalysisFilter("pool", "high", null, "gitlab-ci", "acme/shop", "1a2b");
    assertThat(ids(gitlabShop)).containsExactly(checkout);
    assertThat(history.export(gitlabShop, null, 100))
        .extracting(AnalysisRecord::id)
        .containsExactly(checkout);

    AnalysisFilter mismatch = new AnalysisFilter(null, null, null, "sentry", "acme/shop", null);
    assertThat(ids(mismatch)).isEmpty();
    assertThat(history.export(mismatch, null, 100)).isEmpty();
  }

  @Test
  void oldSignatures_stillWork() {
    assertThat(history.search("login", null, null, 20))
        .extracting(AnalysisSummary::id)
        .containsExactly(login);
    assertThat(history.export(null, null, null, null, 20)).hasSize(3);
    assertThat(history.search(null, 20)).hasSize(3);
  }
}
