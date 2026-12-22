package com.rca.agent.history;

import java.util.regex.Pattern;

/**
 * Which saved analyses to list or export. Every part is optional; blank parts match everything.
 *
 * @param query text to find in the issue description or root cause (case-insensitive)
 * @param severity severity to match, such as {@code HIGH} (case-insensitive)
 * @param feedback review filter: a verdict such as {@code wrong}, {@code reviewed} for any review,
 *     or {@code none} for analyses nobody has reviewed
 * @param source what started the analysis, such as {@code api}, {@code chat}, {@code sentry} or
 *     {@code gitlab-ci} (case-insensitive)
 * @param repo text to find in the analysis's repository path or URL, such as {@code acme/shop}; a
 *     trailing {@code .git} or {@code /} is ignored (case-insensitive)
 * @param commit a commit hash or its start (4 to 40 hex digits) that the analysis named as a
 *     suspect or related commit, to find the incidents a change was blamed for
 */
public record AnalysisFilter(
    String query, String severity, String feedback, String source, String repo, String commit) {

  private static final Pattern COMMIT = Pattern.compile("[0-9a-fA-F]{4,40}");

  /**
   * Checks the commit filter, so a typo is reported instead of quietly matching nothing.
   *
   * @throws IllegalArgumentException when {@code commit} is set but is not 4 to 40 hex digits
   */
  public AnalysisFilter {
    if (commit != null && !commit.isBlank() && !COMMIT.matcher(commit.strip()).matches()) {
      throw new IllegalArgumentException(
          "commit must be a commit hash or its first 4 to 40 hex digits");
    }
  }

  /**
   * A filter on text, severity and review only.
   *
   * @param query text to find, or {@code null}
   * @param severity severity, or {@code null}
   * @param feedback review filter, or {@code null}
   * @return the filter
   */
  public static AnalysisFilter of(String query, String severity, String feedback) {
    return new AnalysisFilter(query, severity, feedback, null, null, null);
  }
}
