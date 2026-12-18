package com.rca.agent.history;

/** A postmortem draft can't be opened as a GitHub issue. */
public class PostmortemIssueException extends RuntimeException {

  /** Why the issue can't be opened. */
  public enum Reason {
    /** No token was given and {@code GITHUB_TOKEN} is not set. */
    NO_TOKEN,
    /** No GitHub repository was given or can be told from the analysis. */
    NO_REPOSITORY,
    /** The repository needs the caller's own token, not the service's. */
    REPOSITORY_NOT_ALLOWED,
    /** GitHub could not be reached or refused to open the issue. */
    GITHUB_ERROR
  }

  private final Reason reason;

  /**
   * Creates the exception.
   *
   * @param reason why the issue can't be opened
   * @param message message for the caller
   */
  public PostmortemIssueException(Reason reason, String message) {
    super(message);
    this.reason = reason;
  }

  /**
   * Returns why the issue can't be opened.
   *
   * @return the reason
   */
  public Reason reason() {
    return reason;
  }
}
