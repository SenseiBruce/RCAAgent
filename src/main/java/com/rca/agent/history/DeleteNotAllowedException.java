package com.rca.agent.history;

/**
 * Thrown when a request to delete a saved analysis is refused: deleting is off because no {@code
 * RCA_HISTORY_DELETE_TOKEN} is set (HTTP 403), or the request doesn't carry that token (HTTP 401).
 */
public class DeleteNotAllowedException extends RuntimeException {

  /** Why the delete was refused. */
  public enum Reason {
    /** No delete token is configured, so deleting over the API is off. */
    DISABLED,
    /** The request has no token, or the wrong one. */
    UNAUTHORIZED
  }

  private final Reason reason;

  public DeleteNotAllowedException(Reason reason, String message) {
    super(message);
    this.reason = reason;
  }

  public Reason reason() {
    return reason;
  }
}
