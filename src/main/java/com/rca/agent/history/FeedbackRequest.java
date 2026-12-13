package com.rca.agent.history;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Body of {@code PUT /api/v1/rca/analyses/{id}/feedback}.
 *
 * @param verdict {@code CORRECT}, {@code PARTIAL} or {@code WRONG}
 * @param note optional note, such as what the real cause turned out to be
 */
public record FeedbackRequest(
    @NotNull FeedbackVerdict verdict, @Size(max = FeedbackRequest.MAX_NOTE_LENGTH) String note) {

  /** Longest note accepted. */
  public static final int MAX_NOTE_LENGTH = 2000;
}
