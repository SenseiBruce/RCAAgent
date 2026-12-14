package com.rca.agent.alert;

/** A GitHub Actions run given by link can't be analyzed. */
public class GitHubRunException extends RuntimeException {

  /** Why the run can't be analyzed. */
  public enum Reason {
    /** GitHub has no such run, or it can't be read with the configured token. */
    NOT_FOUND,
    /** The run is still queued or running. */
    NOT_FINISHED,
    /** The run finished without failing. */
    DID_NOT_FAIL,
    /** GitHub could not be reached or answered with an error. */
    GITHUB_ERROR
  }

  private final Reason reason;

  /**
   * Creates the exception.
   *
   * @param reason why the run can't be analyzed
   * @param message message for the caller
   */
  public GitHubRunException(Reason reason, String message) {
    super(message);
    this.reason = reason;
  }

  /**
   * Returns why the run can't be analyzed.
   *
   * @return the reason
   */
  public Reason reason() {
    return reason;
  }
}
