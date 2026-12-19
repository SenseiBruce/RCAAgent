package com.rca.agent.history;

import static org.assertj.core.api.Assertions.assertThat;

import com.rca.agent.model.RcaResponse;
import com.rca.agent.model.RcaResponse.SuspectCommit;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class AnalysisCsvTest {

  private static final Instant CREATED = Instant.parse("2026-12-18T09:30:00Z");

  @Test
  void render_writesHeaderAndOneRowPerAnalysis() {
    RcaResponse result =
        new RcaResponse(
            "Null user in login",
            "HIGH",
            List.of(),
            List.of(),
            List.of(),
            List.of("Add a null check", "Add a test"),
            CREATED,
            "id-1",
            List.of(
                new SuspectCommit(
                    "abcdef1234567", "dev", "Refactor login", CREATED, List.of("changed it"))));
    PostmortemIssue issue =
        new PostmortemIssue("acme/shop", 7, "https://github.com/acme/shop/issues/7", CREATED);
    AnalysisRecord record =
        new AnalysisRecord(
            "id-1",
            "pagerduty",
            CREATED,
            "Login fails, users see 500",
            "https://github.com/acme/shop",
            "main",
            result,
            new AnalysisFeedback(FeedbackVerdict.CORRECT, "spot on", CREATED),
            List.of(issue));

    String csv = AnalysisCsv.render(List.of(record));

    assertThat(csv)
        .isEqualTo(
            String.join(",", AnalysisCsv.COLUMNS)
                + "\r\n"
                + "id-1,2026-12-18T09:30:00Z,pagerduty,HIGH,\"Login fails, users see 500\","
                + "Null user in login,https://github.com/acme/shop,main,"
                + "\"Add a null check\nAdd a test\",abcdef1,CORRECT,spot on,2026-12-18T09:30:00Z,"
                + "https://github.com/acme/shop/issues/7\r\n");
  }

  @Test
  void render_noAnalyses_isJustTheHeader() {
    assertThat(AnalysisCsv.render(List.of()))
        .isEqualTo(String.join(",", AnalysisCsv.COLUMNS) + "\r\n");
  }

  @Test
  void render_analysisWithoutResultOrReview_leavesThoseColumnsEmpty() {
    AnalysisRecord record =
        new AnalysisRecord("id-2", "api", CREATED, "Slow checkout", null, null, null);

    assertThat(AnalysisCsv.render(List.of(record)))
        .endsWith("id-2,2026-12-18T09:30:00Z,api,,Slow checkout,,,,,,,,,\r\n");
  }

  @Test
  void field_quotesCommasQuotesAndLineBreaks() {
    assertThat(AnalysisCsv.field("plain")).isEqualTo("plain");
    assertThat(AnalysisCsv.field("a,b")).isEqualTo("\"a,b\"");
    assertThat(AnalysisCsv.field("say \"hi\"")).isEqualTo("\"say \"\"hi\"\"\"");
    assertThat(AnalysisCsv.field("two\nlines")).isEqualTo("\"two\nlines\"");
    assertThat(AnalysisCsv.field("")).isEmpty();
  }

  @Test
  void field_defusesSpreadsheetFormulas() {
    assertThat(AnalysisCsv.field("=HYPERLINK(\"http://evil\")"))
        .isEqualTo("\"'=HYPERLINK(\"\"http://evil\"\")\"");
    assertThat(AnalysisCsv.field("+1")).isEqualTo("'+1");
    assertThat(AnalysisCsv.field("-2")).isEqualTo("'-2");
    assertThat(AnalysisCsv.field("@SUM(A1)")).isEqualTo("'@SUM(A1)");
    assertThat(AnalysisCsv.field("a=b")).isEqualTo("a=b");
  }

  @Test
  void fileName_namesTheUtcDay() {
    assertThat(AnalysisCsv.fileName(Instant.parse("2026-12-19T23:59:00Z")))
        .isEqualTo("rca-analyses-2026-12-19.csv");
  }
}
