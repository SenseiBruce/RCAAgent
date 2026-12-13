package com.rca.agent.history;

import java.time.Instant;

/**
 * A person's review of a saved analysis.
 *
 * @param verdict whether the analysis found the real root cause
 * @param note optional note, such as what the real cause turned out to be
 * @param reviewedAt when the review was given
 */
public record AnalysisFeedback(FeedbackVerdict verdict, String note, Instant reviewedAt) {}
