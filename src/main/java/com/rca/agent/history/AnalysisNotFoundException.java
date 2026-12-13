package com.rca.agent.history;

/** Thrown when a saved analysis id is unknown. Mapped to HTTP 404. */
public class AnalysisNotFoundException extends RuntimeException {

  public AnalysisNotFoundException(String id) {
    super("No saved analysis with id " + id);
  }
}
