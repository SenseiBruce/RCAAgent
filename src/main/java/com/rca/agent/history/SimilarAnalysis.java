package com.rca.agent.history;

import java.time.Instant;

/**
 * A saved analysis that looks like another incident.
 *
 * @param id unique id of the saved analysis
 * @param source what started the analysis
 * @param createdAt when the analysis was saved
 * @param issueDescription the issue description, shortened for lists
 * @param severity the severity the analysis assigned
 * @param rootCause the root cause, shortened for lists
 * @param feedback the review verdict, or {@code null} when nobody has reviewed it
 * @param score how alike the two incidents read, from 0 to 1
 */
public record SimilarAnalysis(
    String id,
    String source,
    Instant createdAt,
    String issueDescription,
    String severity,
    String rootCause,
    FeedbackVerdict feedback,
    double score) {

  static SimilarAnalysis of(AnalysisRecord record, double score) {
    AnalysisSummary s = AnalysisSummary.of(record);
    return new SimilarAnalysis(
        s.id(),
        s.source(),
        s.createdAt(),
        s.issueDescription(),
        s.severity(),
        s.rootCause(),
        s.feedback(),
        Math.round(score * 1000) / 1000.0);
  }
}
