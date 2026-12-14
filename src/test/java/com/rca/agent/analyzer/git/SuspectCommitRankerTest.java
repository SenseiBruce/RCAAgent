package com.rca.agent.analyzer.git;

import static org.assertj.core.api.Assertions.assertThat;

import com.rca.agent.analyzer.git.SuspectCommitRanker.ErrorLocation;
import com.rca.agent.model.RcaResponse.GitChange;
import com.rca.agent.model.RcaResponse.SuspectCommit;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SuspectCommitRankerTest {

  private static final Instant T = Instant.parse("2026-12-13T10:00:00Z");
  private static final String USER = "src/main/java/com/acme/UserService.java";

  private static GitChange commit(String id, String... files) {
    return new GitChange(id, "dev-" + id, "message " + id, T, List.of(files));
  }

  @Test
  void commitThatLastChangedTheErrorLines_ranksAboveOneThatOnlyChangedTheFile() {
    List<GitChange> commits =
        List.of(
            commit("aaaa1111", "README.md"),
            commit("bbbb2222", USER),
            commit("cccc3333", USER, "pom.xml"),
            commit("dddd4444", "src/main/java/com/acme/Other.java"));
    List<ErrorLocation> locations =
        List.of(new ErrorLocation(USER, 42, Set.of("cccc3333", "99999999")));

    List<SuspectCommit> suspects = SuspectCommitRanker.rank(commits, locations);

    assertThat(suspects)
        .extracting(SuspectCommit::commitId)
        .containsExactly("cccc3333", "bbbb2222");
    assertThat(suspects.getFirst().reasons())
        .containsExactly(
            "last changed the lines around UserService.java:42",
            "changed " + USER + ", which the errors point at");
    assertThat(suspects.get(1).reasons())
        .containsExactly("changed " + USER + ", which the errors point at");
  }

  @Test
  void fileNamedOnlyByName_matchesByPathEnding_andTiesGoToTheNewerCommit() {
    List<GitChange> commits =
        List.of(
            commit("new00001", "a/PaymentService.java"),
            commit("old00002", "b/PaymentService.java"),
            commit("nope0003", "a/NotPaymentService.java"));

    List<SuspectCommit> suspects =
        SuspectCommitRanker.rank(
            commits, List.of(new ErrorLocation("PaymentService.java", 0, Set.of())));

    assertThat(suspects)
        .extracting(SuspectCommit::commitId)
        .containsExactly("new00001", "old00002");
  }

  @Test
  void keepsAtMostThree_andNothingWithoutLocationsOrMatches() {
    List<GitChange> commits =
        List.of(commit("a1", USER), commit("a2", USER), commit("a3", USER), commit("a4", USER));
    assertThat(SuspectCommitRanker.rank(commits, List.of(new ErrorLocation(USER, 1, Set.of()))))
        .hasSize(SuspectCommitRanker.MAX_SUSPECTS);
    assertThat(SuspectCommitRanker.rank(commits, List.of())).isEmpty();
    assertThat(SuspectCommitRanker.rank(List.of(), List.of(new ErrorLocation(USER, 1, Set.of()))))
        .isEmpty();
    assertThat(
            SuspectCommitRanker.rank(
                List.of(commit("zz", "other.txt")), List.of(new ErrorLocation(USER, 1, Set.of()))))
        .isEmpty();
  }

  @Test
  void commitsNear_readsBlameWithinThreeLines() {
    String blame =
        String.join(
            "\n",
            "aaaa1111 (Ann) L1: package x;",
            "bbbb2222 (Bo (contractor)) L38: a",
            "cccc3333 (Cy) L39: b",
            "dddd4444 (Di) L42: c",
            "eeee5555 (Ed) L45: d",
            "ffff6666 (Fa) L46: e",
            "not a blame line");

    assertThat(SuspectCommitRanker.commitsNear(blame, 42))
        .containsExactly("cccc3333", "dddd4444", "eeee5555");
    assertThat(SuspectCommitRanker.commitsNear(blame, 0)).isEmpty();
    assertThat(SuspectCommitRanker.commitsNear(null, 5)).isEmpty();
  }

  @Test
  void summarizeForLlm_listsReasons() {
    SuspectCommit s =
        new SuspectCommit("cccc3333", "Cy", "Cache users", T, List.of("why one", "why two"));
    assertThat(SuspectCommitRanker.summarizeForLlm(List.of(s)))
        .contains("LIKELY SUSPECT COMMITS")
        .contains("[cccc3333] Cy - Cache users: why one; why two");
    assertThat(SuspectCommitRanker.summarizeForLlm(List.of())).isEmpty();
  }
}
