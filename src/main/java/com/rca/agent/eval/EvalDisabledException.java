package com.rca.agent.eval;

/** Thrown when the evaluation API is called while {@code rca.eval.enabled} is false. */
public class EvalDisabledException extends RuntimeException {

  public EvalDisabledException() {
    super("Evaluation runs are turned off. Set RCA_EVAL_ENABLED=true to use them.");
  }
}
