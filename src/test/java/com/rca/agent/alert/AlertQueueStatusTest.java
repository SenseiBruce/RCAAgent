package com.rca.agent.alert;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.rca.agent.config.RcaProperties;
import com.rca.agent.service.RcaService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class AlertQueueStatusTest {

  private static AlertService service(RcaProperties properties, ExecutorService executor) {
    return new AlertService(
        properties,
        mock(RcaService.class),
        mock(GitHubActionsLogFetcher.class),
        mock(SlackNotifier.class),
        new SimpleMeterRegistry(),
        executor);
  }

  @Test
  void pool_reportsWaitingAndRunningAlerts() throws Exception {
    ThreadPoolExecutor pool =
        new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(3));
    CountDownLatch release = new CountDownLatch(1);
    CountDownLatch started = new CountDownLatch(1);
    try {
      pool.execute(
          () -> {
            started.countDown();
            awaitQuietly(release);
          });
      pool.execute(() -> awaitQuietly(release));
      assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

      AlertService.QueueStatus status = service(new RcaProperties(), pool).queueStatus();

      assertThat(status.queued()).isEqualTo(1);
      assertThat(status.running()).isEqualTo(1);
      assertThat(status.capacity()).isEqualTo(3);
      assertThat(status.workers()).isEqualTo(1);
    } finally {
      release.countDown();
      pool.shutdown();
      pool.awaitTermination(5, TimeUnit.SECONDS);
    }
  }

  @Test
  void otherExecutors_reportTheSettings() {
    RcaProperties properties = new RcaProperties();
    properties.getAlerts().setQueueCapacity(7);
    properties.getAlerts().setWorkers(3);

    AlertService service = service(properties, new DirectExecutorService());

    assertThat(service.queueStatus()).isEqualTo(new AlertService.QueueStatus(0, 0, 7, 3));
  }

  private static void awaitQuietly(CountDownLatch latch) {
    try {
      latch.await(5, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
