package com.rca.agent.history;

import com.fasterxml.jackson.annotation.JsonCreator;
import java.util.Locale;

/** A reviewer's verdict on a saved analysis. */
public enum FeedbackVerdict {
  /** The analysis found the real root cause. */
  CORRECT,
  /** The analysis was on the right track but missed part of the cause. */
  PARTIAL,
  /** The analysis blamed the wrong thing. */
  WRONG;

  /**
   * Parses a verdict, ignoring case and surrounding spaces.
   *
   * @param value the verdict name, such as {@code correct}
   * @return the verdict
   * @throws IllegalArgumentException when the value is not a known verdict
   */
  @JsonCreator
  public static FeedbackVerdict parse(String value) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException("verdict must be CORRECT, PARTIAL or WRONG");
    }
    try {
      return valueOf(value.strip().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(
          "Unknown verdict '" + value + "'; use CORRECT, PARTIAL or WRONG", e);
    }
  }
}
