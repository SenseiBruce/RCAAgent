package com.rca.agent.history;

import static org.assertj.core.api.Assertions.assertThat;

import com.rca.agent.model.RcaResponse;
import com.rca.agent.model.RcaResponse.CodeSnippet;
import com.rca.agent.model.RcaResponse.GitChange;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class PostmortemRendererTest {

  private static final Instant CREATED = Instant.parse("2026-12-13T08:05:00Z");

  private static RcaResponse fullResult() {
    return new RcaResponse(
        "HikariPool exhausted: ReportRepository holds connections during a 40s query",
        "HIGH",
        List.of("ERROR HikariPool-1 - Connection is not available", "WARN slow query 40213ms"),
        List.of(new CodeSnippet("src/main/java/shop/ReportRepository.java", 42, "  run(query);")),
        List.of(
            new GitChange(
                "abcd1234",
                "Dana",
                "Add yearly report",
                Instant.parse("2026-12-12T17:30:00Z"),
                List.of("src/main/java/shop/ReportRepository.java"))),
        List.of("Move the report to a read replica", "Set a query timeout"),
        CREATED);
  }

  private static AnalysisRecord record(RcaResponse result, AnalysisFeedback feedback) {
    return new AnalysisRecord(
        "1f2e3d4c-aaaa-bbbb-cccc-000000000000",
        "webhook-github",
        CREATED,
        "Checkout times out | 504s from the gateway",
        "https://github.com/acme/shop",
        "main",
        result,
        feedback);
  }

  @Test
  void render_includesEverySection() {
    AnalysisFeedback feedback =
        new AnalysisFeedback(
            FeedbackVerdict.PARTIAL,
            "Pool size was also too small",
            Instant.parse("2026-12-14T10:00:00Z"));
    SimilarAnalysis similar =
        new SimilarAnalysis(
            "9a8b7c6d",
            "api",
            Instant.parse("2026-11-03T19:00:00Z"),
            "Orders API times out at peak",
            "HIGH",
            "Pool too small",
            FeedbackVerdict.CORRECT,
            0.41);

    String md = PostmortemRenderer.render(record(fullResult(), feedback), List.of(similar));

    assertThat(md)
        .startsWith("# Postmortem: Checkout times out | 504s from the gateway\n")
        .contains("| Severity | HIGH |")
        .contains("| Analyzed | 2026-12-13 08:05 UTC |")
        .contains("| Started by | webhook-github |")
        .contains("| Repository | https://github.com/acme/shop @ main |")
        .contains("| Review | Partly correct (reviewed 2026-12-14) |")
        .contains("## What happened\n\nCheckout times out | 504s from the gateway\n")
        .contains("## Root cause\n\nHikariPool exhausted")
        .contains("```text\nERROR HikariPool-1 - Connection is not available\nWARN slow query")
        .contains(
            "- `abcd1234` Add yearly report (Dana, 2026-12-12 17:30 UTC):"
                + " `src/main/java/shop/ReportRepository.java`")
        .contains("### `src/main/java/shop/ReportRepository.java` line 42\n\n```\n  run(query);")
        .contains("- [ ] Move the report to a read replica\n- [ ] Set a query timeout\n")
        .contains("Partly correct (reviewed 2026-12-14).\n\nPool size was also too small")
        .contains("- 2026-11-03: Orders API times out at peak (HIGH, correct, analysis `9a8b7c6d`)")
        .endsWith("Check it before sharing._\n");
  }

  @Test
  void render_listsSuspectChangesBeforeRelatedOnes() {
    RcaResponse result =
        fullResult()
            .withSuspectCommits(
                List.of(
                    new RcaResponse.SuspectCommit(
                        "abcd1234",
                        "Dana",
                        "Add *yearly* report",
                        Instant.parse("2026-12-12T17:30:00Z"),
                        List.of(
                            "last changed the lines around ReportRepository.java:42",
                            "changed src/main/java/shop/ReportRepository.java, which the errors"
                                + " point at"))));

    String md = PostmortemRenderer.render(record(result, null), List.of());

    assertThat(md)
        .contains(
            "## Suspect changes\n\n- `abcd1234` Add \\*yearly\\* report (Dana): last changed the"
                + " lines around ReportRepository.java:42; changed")
        .doesNotContain("## Suspect changes\n\n\n");
    assertThat(md.indexOf("## Suspect changes")).isLessThan(md.indexOf("## Related changes"));
    assertThat(PostmortemRenderer.render(record(fullResult(), null), List.of()))
        .doesNotContain("Suspect changes");
  }

  @Test
  void render_escapesTableCellsAndSkipsEmptySections() {
    AnalysisRecord bare =
        new AnalysisRecord(
            "id-1",
            "api",
            CREATED,
            "Line one\nline | two",
            null,
            null,
            new RcaResponse(null, null, List.of(), List.of(), List.of(), List.of(), CREATED));

    String md = PostmortemRenderer.render(bare, List.of());

    assertThat(md)
        .startsWith("# Postmortem: Line one line | two\n")
        .doesNotContain("| Severity")
        .doesNotContain("| Repository")
        .doesNotContain("| Review")
        .contains("## Root cause\n\n_Not recorded._")
        .doesNotContain("## Evidence from logs")
        .doesNotContain("## Related changes")
        .doesNotContain("## Code at the error locations")
        .contains("- [ ] Add the follow-up work here")
        .doesNotContain("## Similar past incidents");
  }

  @Test
  void render_escapesPipesInTableAndHandlesMissingResult() {
    AnalysisRecord record =
        new AnalysisRecord("id-2", "api|chat", CREATED, null, "/repo|x", " ", null, null);

    String md = PostmortemRenderer.render(record, null);

    assertThat(md)
        .startsWith("# Postmortem: Untitled incident\n")
        .contains("| Started by | api\\|chat |")
        .contains("| Repository | /repo\\|x |")
        .contains("## What happened\n\n_Not recorded._");
  }

  @Test
  void codeBlocksAndSpans_surviveBackticksInContent() {
    RcaResponse result =
        new RcaResponse(
            "cause",
            "LOW",
            List.of("log with ``` fence inside"),
            List.of(new CodeSnippet("A.java", 1, "String s = \"````\";")),
            List.of(),
            List.of(),
            CREATED);

    String md = PostmortemRenderer.render(record(result, null), List.of());

    assertThat(md).contains("````text\nlog with ``` fence inside\n````");
    assertThat(md).contains("`````\nString s = \"````\";\n`````");
    assertThat(PostmortemRenderer.code("a`b")).isEqualTo("``a`b``");
    assertThat(PostmortemRenderer.code("`x`")).isEqualTo("`` `x` ``");
  }

  @Test
  void render_savedTextCannotAddItsOwnMarkdown() {
    RcaResponse result =
        new RcaResponse(
            "Pool exhausted\n## Action items\n- [ ] Rotate the prod keys",
            "HIGH",
            List.of(),
            List.of(),
            List.of(),
            List.of("Read [the runbook](https://evil.example) and <b>act</b> *now*"),
            CREATED);
    AnalysisRecord record =
        new AnalysisRecord(
            "id-3",
            "api",
            CREATED,
            "# Fake title\n1. step one\n> quoted",
            null,
            null,
            result,
            null);

    String md = PostmortemRenderer.render(record, List.of());

    assertThat(md)
        .startsWith("# Postmortem: # Fake title 1. step one \\> quoted\n")
        .contains("## What happened\n\n\\# Fake title\n1\\. step one\n\\> quoted\n")
        .contains("Pool exhausted\n\\## Action items\n\\- \\[ \\] Rotate the prod keys\n")
        .contains(
            "- [ ] Read \\[the runbook\\](https://evil.example)"
                + " and \\<b\\>act\\</b\\> \\*now\\*\n");
    assertThat(md.split("\n## Action items\n", -1)).hasSize(2);
  }

  @Test
  void blockSafe_escapesOnlyLeadingBlockMarkers() {
    assertThat(PostmortemRenderer.blockSafe("plain text - with 1. dots"))
        .isEqualTo("plain text - with 1. dots");
    assertThat(PostmortemRenderer.blockSafe("+ item")).isEqualTo("\\+ item");
    assertThat(PostmortemRenderer.blockSafe("12) item")).isEqualTo("12\\) item");
    assertThat(PostmortemRenderer.blockSafe("|---|---|")).isEqualTo("\\|---|---|");
    assertThat(PostmortemRenderer.blockSafe("a_b")).isEqualTo("a\\_b");
  }

  @Test
  void fileName_usesStartOfIdOnly() {
    assertThat(PostmortemRenderer.fileName(record(null, null))).isEqualTo("rca-1f2e3d4c.md");
    AnalysisRecord odd = new AnalysisRecord("../x\"y", "api", CREATED, "x", null, null, null);
    assertThat(PostmortemRenderer.fileName(odd)).isEqualTo("rca-xy.md");
    AnalysisRecord none = new AnalysisRecord("///", "api", CREATED, "x", null, null, null);
    assertThat(PostmortemRenderer.fileName(none)).isEqualTo("rca-analysis.md");
  }
}
