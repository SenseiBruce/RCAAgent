package com.rca.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rca.agent.config.RcaProperties;
import com.rca.agent.model.RcaRequest;
import com.rca.agent.model.RcaResponse;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class AnalysisCacheTest {

  private static final RcaRequest REQUEST =
      new RcaRequest("Checkout fails", null, "ERROR NPE at Cart.java:12", "/repo", "main", null);

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-22T10:00:00Z"));
  private final AtomicInteger calls = new AtomicInteger();

  private AnalysisCache cache(Duration ttl, int maxEntries) {
    return new AnalysisCache(ttl, maxEntries, clock, meters);
  }

  private RcaResponse analysis(String rootCause) {
    calls.incrementAndGet();
    return new RcaResponse(rootCause, "HIGH", List.of(), List.of(), List.of(), List.of(), null)
        .withAnalysisId("id-" + calls.get());
  }

  private RcaResponse get(AnalysisCache cache, RcaRequest request, String rootCause) {
    return cache.getOrAnalyze(request, r -> true, () -> analysis(rootCause));
  }

  private static RcaRequest request(String logs, String branch, String window) {
    return new RcaRequest("Checkout fails", null, logs, "/repo", branch, window);
  }

  private double count(String result) {
    var counter = meters.find("rca.analysis.cache").tag("result", result).counter();
    return counter == null ? 0 : counter.count();
  }

  @Test
  void theSameRequestAgainGetsTheEarlierAnswer() {
    AnalysisCache cache = cache(Duration.ofMinutes(10), 100);

    RcaResponse first = get(cache, REQUEST, "missing null check");
    RcaResponse second = get(cache, request("ERROR NPE at Cart.java:12", "main", null), "other");

    assertThat(second).isSameAs(first);
    assertThat(second.analysisId()).isEqualTo("id-1");
    assertThat(calls).hasValue(1);
    assertThat(count("miss")).isEqualTo(1);
    assertThat(count("hit")).isEqualTo(1);
  }

  @Test
  void anyDifferenceIsANewAnalysis() {
    AnalysisCache cache = cache(Duration.ofMinutes(10), 100);
    get(cache, REQUEST, "a");

    get(cache, request("ERROR NPE at Cart.java:13", "main", null), "b");
    get(cache, request("ERROR NPE at Cart.java:12", "dev", null), "c");
    get(cache, request("ERROR NPE at Cart.java:12", "main", "1h"), "d");

    assertThat(calls).hasValue(4);
  }

  @Test
  void partsDoNotRunTogether() {
    RcaRequest a = new RcaRequest("ab", null, "c", null, null, null);
    RcaRequest b = new RcaRequest("a", null, "bc", null, null, null);
    RcaRequest c = new RcaRequest("a", null, null, null, null, null);
    RcaRequest d = new RcaRequest("a", null, "", null, null, null);

    assertThat(AnalysisCache.key(a)).isNotEqualTo(AnalysisCache.key(b));
    assertThat(AnalysisCache.key(c)).isNotEqualTo(AnalysisCache.key(d));
    assertThat(AnalysisCache.key(a)).hasSize(64).doesNotContain("ab");
  }

  @Test
  void answersExpireAfterTheTimeToLive() {
    AnalysisCache cache = cache(Duration.ofMinutes(10), 100);
    get(cache, REQUEST, "first");

    clock.advance(Duration.ofMinutes(10));
    RcaResponse later = get(cache, REQUEST, "second");

    assertThat(later.rootCause()).isEqualTo("second");
    assertThat(calls).hasValue(2);
  }

  @Test
  void anAnswerThatIsNoLongerValidIsAnalyzedAgain() {
    AnalysisCache cache = cache(Duration.ofMinutes(10), 100);
    get(cache, REQUEST, "deleted since");

    RcaResponse again =
        cache.getOrAnalyze(REQUEST, r -> !"id-1".equals(r.analysisId()), () -> analysis("fresh"));

    assertThat(again.rootCause()).isEqualTo("fresh");
    assertThat(calls).hasValue(2);
  }

  @Test
  void zeroTimeToLiveTurnsItOff() {
    AnalysisCache cache = cache(Duration.ZERO, 100);

    get(cache, REQUEST, "a");
    get(cache, REQUEST, "b");

    assertThat(cache.isEnabled()).isFalse();
    assertThat(calls).hasValue(2);
    assertThat(cache.size()).isZero();
  }

  @Test
  void logFilesAreNeverCached() {
    AnalysisCache cache = cache(Duration.ofMinutes(10), 100);
    RcaRequest fromFile =
        new RcaRequest("Checkout fails", "/var/log/app.log", null, null, null, null);

    get(cache, fromFile, "a");
    get(cache, fromFile, "b");

    assertThat(calls).hasValue(2);
  }

  @Test
  void failuresAreNotKept() {
    AnalysisCache cache = cache(Duration.ofMinutes(10), 100);

    Supplier<RcaResponse> failing =
        () -> {
          throw new IllegalStateException("provider down");
        };

    assertThatThrownBy(() -> cache.getOrAnalyze(REQUEST, r -> true, failing))
        .hasMessage("provider down");
    RcaResponse retry = get(cache, REQUEST, "works now");

    assertThat(retry.rootCause()).isEqualTo("works now");
  }

  @Test
  void dropsTheLeastRecentlyUsedPastTheLimit() {
    AnalysisCache cache = cache(Duration.ofMinutes(10), 2);
    RcaRequest b = new RcaRequest("B", null, null, null, null, null);
    RcaRequest c = new RcaRequest("C", null, null, null, null, null);
    get(cache, REQUEST, "a");
    get(cache, b, "b");
    get(cache, REQUEST, "a again");

    get(cache, c, "c");

    assertThat(cache.size()).isEqualTo(2);
    assertThat(get(cache, REQUEST, "x").rootCause()).isEqualTo("a");
    assertThat(get(cache, b, "b again").rootCause()).isEqualTo("b again");
  }

  @Test
  void aRequestThatArrivesWhileTheSameOneRunsSharesItsAnswer() throws Exception {
    AnalysisCache cache = cache(Duration.ofMinutes(10), 100);
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    Supplier<RcaResponse> slow =
        () -> {
          started.countDown();
          await(release);
          return analysis("slow");
        };
    try {
      Future<RcaResponse> first = pool.submit(() -> cache.getOrAnalyze(REQUEST, r -> true, slow));
      assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
      Future<RcaResponse> second = pool.submit(() -> get(cache, REQUEST, "duplicate"));
      for (int i = 0; i < 1000 && count("shared") == 0; i++) Thread.sleep(5);
      release.countDown();

      assertThat(second.get(5, TimeUnit.SECONDS)).isSameAs(first.get(5, TimeUnit.SECONDS));
      assertThat(calls).hasValue(1);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void readsItsSettings() {
    RcaProperties properties = new RcaProperties();
    assertThat(properties.getAnalysisCache().getTtl()).isEqualTo(Duration.ofMinutes(10));
    assertThat(new AnalysisCache(properties, meters).isEnabled()).isTrue();

    properties.getAnalysisCache().setTtl(Duration.ZERO);
    assertThat(new AnalysisCache(properties, meters).isEnabled()).isFalse();
    assertThat(AnalysisCache.disabled().isEnabled()).isFalse();
  }

  private static void await(CountDownLatch latch) {
    try {
      latch.await(5, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private static final class MutableClock extends Clock {
    private Instant now;

    MutableClock(Instant now) {
      this.now = now;
    }

    void advance(Duration d) {
      now = now.plus(d);
    }

    @Override
    public ZoneOffset getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
