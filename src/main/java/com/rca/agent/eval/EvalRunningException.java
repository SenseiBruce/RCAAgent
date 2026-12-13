package com.rca.agent.eval;

/** Thrown when an evaluation run is requested while another one is still running. */
public class EvalRunningException extends RuntimeException {

  public EvalRunningException() {
    super("An evaluation run is already in progress. Try again when it has finished.");
  }
}
