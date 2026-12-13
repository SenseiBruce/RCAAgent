package com.rca.agent.alert;

import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/** Runs tasks on the caller's thread; can be told to reject, to mimic a full queue. */
class DirectExecutorService extends AbstractExecutorService {

  private boolean shutdown;
  boolean reject;

  @Override
  public void execute(Runnable command) {
    if (reject || shutdown) throw new RejectedExecutionException("full");
    command.run();
  }

  @Override
  public void shutdown() {
    shutdown = true;
  }

  @Override
  public List<Runnable> shutdownNow() {
    shutdown = true;
    return List.of();
  }

  @Override
  public boolean isShutdown() {
    return shutdown;
  }

  @Override
  public boolean isTerminated() {
    return shutdown;
  }

  @Override
  public boolean awaitTermination(long timeout, TimeUnit unit) {
    return true;
  }
}
