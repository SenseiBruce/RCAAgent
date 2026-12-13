package com.rca.agent.history;

import java.time.Instant;

/**
 * Short form of a saved analysis for list views.
 *
 * @param id unique id of the saved analysis
 * @param source what started the analysis
 * @param createdAt when the analysis was saved
 * @param issueDescription the issue description, shortened for lists
 * @param severity the severity the analysis assigned
 * @param rootCause the root cause, shortened for lists
 * @param feedback the review verdict, or {@code null} when nobody has reviewed it
 */
public record AnalysisSummary(
    String id,
    String source,
    Instant createdAt,
    String issueDescription,
    String severity,
    String rootCause,
    FeedbackVerdict feedback) {

  static final int PREVIEW_LENGTH = 200;

  /** Creates a summary of an analysis that has not been reviewed. */
  public AnalysisSummary(
      String id,
      String source,
      Instant createdAt,
      String issueDescription,
      String severity,
      String rootCause) {
    this(id, source, createdAt, issueDescription, severity, rootCause, null);
  }

  static AnalysisSummary of(AnalysisRecord record) {
    return new AnalysisSummary(
        record.id(),
        record.source(),
        record.createdAt(),
        shorten(record.issueDescription()),
        record.result() == null ? null : record.result().severity(),
        record.result() == null ? null : shorten(record.result().rootCause()),
        record.feedback() == null ? null : record.feedback().verdict());
  }

  private static String shorten(String text) {
    if (text == null || text.length() <= PREVIEW_LENGTH) return text;
    return text.substring(0, PREVIEW_LENGTH - 1) + "…";
  }
}
