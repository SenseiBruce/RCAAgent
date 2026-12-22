package com.rca.agent.ratelimit;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * A token bucket for each client: a client may make up to {@code requestsPerMinute} requests at
 * once, and gets them back evenly over a minute.
 *
 * <p>Clients whose bucket has filled up again are forgotten once more than {@value #MAX_CLIENTS}
 * are tracked, so the map can't grow without bound.
 */
public class RateLimiter {

  /** Clients tracked before idle ones are forgotten. */
  static final int MAX_CLIENTS = 10_000;

  private static final long MINUTE_NANOS = 60_000_000_000L;

  private final int requestsPerMinute;
  private final LongSupplier nanoTime;
  private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();

  /**
   * Creates a limiter.
   *
   * @param requestsPerMinute requests a client may make per minute; must be at least 1
   */
  public RateLimiter(int requestsPerMinute) {
    this(requestsPerMinute, System::nanoTime);
  }

  RateLimiter(int requestsPerMinute, LongSupplier nanoTime) {
    if (requestsPerMinute < 1) {
      throw new IllegalArgumentException("requestsPerMinute must be at least 1");
    }
    this.requestsPerMinute = requestsPerMinute;
    this.nanoTime = nanoTime;
  }

  /** Returns the requests a client may make per minute. */
  public int requestsPerMinute() {
    return requestsPerMinute;
  }

  /**
   * Takes one request from a client's bucket.
   *
   * @param client who is asking, such as an IP address
   * @return whether the request may go ahead, how many are left and, if not, when to try again
   */
  public Decision tryAcquire(String client) {
    long now = nanoTime.getAsLong();
    if (buckets.size() > MAX_CLIENTS) forgetIdle(now);
    Bucket bucket = buckets.computeIfAbsent(client, k -> new Bucket(requestsPerMinute, now));
    synchronized (bucket) {
      bucket.refill(now, requestsPerMinute);
      if (bucket.tokens >= 1) {
        bucket.tokens -= 1;
        return new Decision(true, (int) bucket.tokens, 0);
      }
      double missing = 1 - bucket.tokens;
      long waitNanos = (long) Math.ceil(missing * MINUTE_NANOS / requestsPerMinute);
      long seconds = Math.max(1, (waitNanos + 999_999_999L) / 1_000_000_000L);
      return new Decision(false, 0, seconds);
    }
  }

  /** Returns how many clients are tracked. */
  int trackedClients() {
    return buckets.size();
  }

  private void forgetIdle(long now) {
    buckets.values().removeIf(bucket -> bucket.isFull(now, requestsPerMinute));
  }

  /**
   * The answer for one request.
   *
   * @param allowed whether the request may go ahead
   * @param remaining requests the client has left right now
   * @param retryAfterSeconds when a refused client may try again, in whole seconds; 0 if allowed
   */
  public record Decision(boolean allowed, int remaining, long retryAfterSeconds) {}

  private static final class Bucket {
    private double tokens;
    private long updated;

    Bucket(int capacity, long now) {
      this.tokens = capacity;
      this.updated = now;
    }

    void refill(long now, int capacity) {
      long elapsed = now - updated;
      if (elapsed <= 0) return;
      tokens = Math.min(capacity, tokens + (double) elapsed * capacity / MINUTE_NANOS);
      updated = now;
    }

    synchronized boolean isFull(long now, int capacity) {
      refill(now, capacity);
      return tokens >= capacity;
    }
  }
}
