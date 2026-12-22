package com.rca.agent.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class RateLimiterTest {

  private static final long SECOND = 1_000_000_000L;

  private final AtomicLong now = new AtomicLong(0);

  @Test
  void allowsUpToTheLimitAtOnce_thenRefuses() {
    RateLimiter limiter = new RateLimiter(3, now::get);

    assertThat(limiter.tryAcquire("a").remaining()).isEqualTo(2);
    assertThat(limiter.tryAcquire("a").remaining()).isEqualTo(1);
    assertThat(limiter.tryAcquire("a").allowed()).isTrue();

    RateLimiter.Decision refused = limiter.tryAcquire("a");
    assertThat(refused.allowed()).isFalse();
    assertThat(refused.remaining()).isZero();
    assertThat(refused.retryAfterSeconds()).isEqualTo(20);
  }

  @Test
  void requestsComeBackEvenlyOverAMinute() {
    RateLimiter limiter = new RateLimiter(6, now::get);
    for (int i = 0; i < 6; i++) {
      assertThat(limiter.tryAcquire("a").allowed()).isTrue();
    }
    assertThat(limiter.tryAcquire("a").allowed()).isFalse();

    now.addAndGet(9 * SECOND);
    assertThat(limiter.tryAcquire("a").allowed()).isFalse();
    assertThat(limiter.tryAcquire("a").retryAfterSeconds()).isEqualTo(1);

    now.addAndGet(1 * SECOND);
    assertThat(limiter.tryAcquire("a").allowed()).isTrue();
    assertThat(limiter.tryAcquire("a").allowed()).isFalse();
  }

  @Test
  void neverStoresMoreThanTheLimit() {
    RateLimiter limiter = new RateLimiter(2, now::get);
    now.addAndGet(3600 * SECOND);

    assertThat(limiter.tryAcquire("a").allowed()).isTrue();
    assertThat(limiter.tryAcquire("a").allowed()).isTrue();
    assertThat(limiter.tryAcquire("a").allowed()).isFalse();
  }

  @Test
  void clientsHaveSeparateLimits() {
    RateLimiter limiter = new RateLimiter(1, now::get);

    assertThat(limiter.tryAcquire("a").allowed()).isTrue();
    assertThat(limiter.tryAcquire("a").allowed()).isFalse();
    assertThat(limiter.tryAcquire("b").allowed()).isTrue();
  }

  @Test
  void forgetsIdleClientsOnceTooManyAreTracked() {
    RateLimiter limiter = new RateLimiter(1, now::get);
    for (int i = 0; i <= RateLimiter.MAX_CLIENTS; i++) {
      limiter.tryAcquire("client-" + i);
    }
    assertThat(limiter.trackedClients()).isEqualTo(RateLimiter.MAX_CLIENTS + 1);

    now.addAndGet(60 * SECOND);
    limiter.tryAcquire("newcomer");

    assertThat(limiter.trackedClients()).isEqualTo(1);
  }

  @Test
  void keepsClientsThatAreStillLimited() {
    RateLimiter limiter = new RateLimiter(1, now::get);
    for (int i = 0; i <= RateLimiter.MAX_CLIENTS; i++) {
      limiter.tryAcquire("client-" + i);
    }

    limiter.tryAcquire("newcomer");

    assertThat(limiter.trackedClients()).isEqualTo(RateLimiter.MAX_CLIENTS + 2);
    assertThat(limiter.tryAcquire("client-0").allowed()).isFalse();
  }

  @Test
  void rejectsALimitBelowOne() {
    assertThatThrownBy(() -> new RateLimiter(0)).isInstanceOf(IllegalArgumentException.class);
  }
}
