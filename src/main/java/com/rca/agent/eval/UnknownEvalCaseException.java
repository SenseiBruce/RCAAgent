package com.rca.agent.eval;

import java.util.Collection;

/** Thrown when a run names a case id that is not in the evaluation set. */
public class UnknownEvalCaseException extends RuntimeException {

  public UnknownEvalCaseException(Collection<String> ids) {
    super("Unknown evaluation case: " + String.join(", ", ids));
  }
}
