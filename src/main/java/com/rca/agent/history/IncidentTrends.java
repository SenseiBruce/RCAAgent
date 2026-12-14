package com.rca.agent.history;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * How incidents add up over a recent window: counts per day and severity, the files that keep
 * coming up, and incidents that keep coming back.
 *
 * @param from start of the window (inclusive)
 * @param to end of the window (exclusive)
 * @param zone time zone the days are counted in
 * @param days number of days in the window
 * @param total analyses saved in the window
 * @param bySeverity analyses per severity, most severe first
 * @param bySource analyses per source, such as {@code api}, {@code chat} or a webhook, most first
 * @param perDay one entry per day, oldest first, including days with no incidents
 * @param hotFiles files named by two or more analyses, most incidents first
 * @param recurring groups of two or more analyses that read alike, largest first
 */
public record IncidentTrends(
    Instant from,
    Instant to,
    String zone,
    int days,
    int total,
    Map<String, Integer> bySeverity,
    Map<String, Integer> bySource,
    List<DayCount> perDay,
    List<HotFile> hotFiles,
    List<RecurringIncident> recurring) {

  /**
   * Incidents on one day.
   *
   * @param date the day, as {@code yyyy-MM-dd} in the window's time zone
   * @param total analyses saved that day
   * @param bySeverity analyses that day per severity seen in the window, zeros included
   */
  public record DayCount(String date, int total, Map<String, Integer> bySeverity) {}

  /**
   * A file that several incidents pointed at, in a code snippet or a related commit.
   *
   * @param path the file path
   * @param incidents analyses that named it
   * @param lastSeen when the latest of them was saved
   * @param analysisIds ids of those analyses, newest first, at most ten
   */
  public record HotFile(String path, int incidents, Instant lastSeen, List<String> analysisIds) {}

  /**
   * Incidents that read alike, so the same problem may be coming back.
   *
   * @param issueDescription the newest one's issue description, shortened for lists
   * @param severity the newest one's severity
   * @param count analyses in the group
   * @param firstSeen when the oldest was saved
   * @param lastSeen when the newest was saved
   * @param analysisIds ids in the group, newest first, at most ten
   */
  public record RecurringIncident(
      String issueDescription,
      String severity,
      int count,
      Instant firstSeen,
      Instant lastSeen,
      List<String> analysisIds) {}
}
