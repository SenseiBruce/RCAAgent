package com.rca.agent.eval;

/** Thrown when no saved evaluation run has the requested id. */
public class EvalRunNotFoundException extends RuntimeException {

  public EvalRunNotFoundException() {
    super("No saved evaluation run has that id.");
  }
}
