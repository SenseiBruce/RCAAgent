package com.rca.agent.history;

import com.rca.agent.model.RcaResponse;
import com.rca.agent.model.RcaResponse.SuspectCommit;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Writes saved analyses as CSV (RFC 4180: comma-separated, CRLF line ends, fields with commas,
 * quotes or line breaks in double quotes), one row per analysis, for spreadsheets and incident
 * reviews.
 *
 * <p>Issue descriptions can come from webhooks, so any field that a spreadsheet would read as a
 * formula (starting with {@code =}, {@code +}, {@code -}, {@code @}, a tab or a carriage return)
 * gets a leading {@code '}.
 */
public final class AnalysisCsv {

  /** The header row, in column order. */
  static final List<String> COLUMNS =
      List.of(
          "id",
          "created_at",
          "source",
          "severity",
          "issue",
          "root_cause",
          "repo",
          "branch",
          "recommendations",
          "suspect_commits",
          "review",
          "review_note",
          "reviewed_at",
          "postmortem_issues");

  private static final String CRLF = "\r\n";
  private static final int SHORT_HASH = 7;

  private AnalysisCsv() {}

  /**
   * Renders analyses as CSV with a header row.
   *
   * @param records the analyses, in the order they should appear
   * @return the CSV text
   */
  public static String render(List<AnalysisRecord> records) {
    StringBuilder csv = new StringBuilder();
    appendRow(csv, COLUMNS);
    for (AnalysisRecord record : records) {
      appendRow(csv, row(record));
    }
    return csv.toString();
  }

  /**
   * File name for an export made today (UTC).
   *
   * @return the file name
   */
  public static String fileName() {
    return fileName(Instant.now());
  }

  /**
   * File name for an export made on a given day, such as {@code rca-analyses-2026-12-19.csv}.
   *
   * @param now the time of the export
   * @return the file name
   */
  public static String fileName(Instant now) {
    return "rca-analyses-" + LocalDate.ofInstant(now, ZoneOffset.UTC) + ".csv";
  }

  private static List<String> row(AnalysisRecord r) {
    RcaResponse result = r.result();
    AnalysisFeedback feedback = r.feedback();
    return List.of(
        text(r.id()),
        text(r.createdAt()),
        text(r.source()),
        result == null ? "" : text(result.severity()),
        text(r.issueDescription()),
        result == null ? "" : text(result.rootCause()),
        text(r.repoPath()),
        text(r.branch()),
        result == null ? "" : lines(result.recommendations()),
        result == null ? "" : suspects(result.suspectCommits()),
        feedback == null ? "" : text(feedback.verdict()),
        feedback == null ? "" : text(feedback.note()),
        feedback == null ? "" : text(feedback.reviewedAt()),
        r.postmortemIssues().stream()
            .map(PostmortemIssue::url)
            .filter(Objects::nonNull)
            .collect(Collectors.joining(" ")));
  }

  private static String suspects(List<SuspectCommit> suspects) {
    return suspects.stream()
        .map(SuspectCommit::commitId)
        .filter(Objects::nonNull)
        .map(id -> id.substring(0, Math.min(SHORT_HASH, id.length())))
        .collect(Collectors.joining(" "));
  }

  private static String lines(List<String> items) {
    if (items == null) return "";
    return items.stream().filter(Objects::nonNull).collect(Collectors.joining("\n"));
  }

  private static String text(Object value) {
    return value == null ? "" : value.toString();
  }

  private static void appendRow(StringBuilder csv, List<String> fields) {
    for (int i = 0; i < fields.size(); i++) {
      if (i > 0) csv.append(',');
      csv.append(field(fields.get(i)));
    }
    csv.append(CRLF);
  }

  /**
   * Escapes one field: defuses spreadsheet formulas, then quotes it when it holds a comma, quote or
   * line break.
   */
  static String field(String value) {
    String safe = value;
    if (!safe.isEmpty() && "=+-@\t\r".indexOf(safe.charAt(0)) >= 0) safe = "'" + safe;
    if (safe.indexOf(',') < 0
        && safe.indexOf('"') < 0
        && safe.indexOf('\n') < 0
        && safe.indexOf('\r') < 0) {
      return safe;
    }
    return '"' + safe.replace("\"", "\"\"") + '"';
  }
}
