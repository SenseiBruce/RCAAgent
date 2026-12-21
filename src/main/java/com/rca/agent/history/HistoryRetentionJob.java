package com.rca.agent.history;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes analyses older than {@code rca.history.max-age} once an hour, so history kept on disk
 * doesn't grow without bound when few new analyses come in. Analyses past that age are also dropped
 * on startup and whenever a new one is saved.
 */
@Component
public class HistoryRetentionJob {

  private final AnalysisHistoryService history;

  public HistoryRetentionJob(AnalysisHistoryService history) {
    this.history = history;
  }

  /** Deletes expired analyses; does nothing when no maximum age is set. */
  @Scheduled(fixedDelayString = "PT1H", initialDelayString = "PT1H")
  public void pruneExpired() {
    history.pruneExpired();
  }
}
