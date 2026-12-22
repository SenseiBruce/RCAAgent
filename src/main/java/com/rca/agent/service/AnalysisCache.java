package com.rca.agent.service;

import com.rca.agent.config.RcaProperties;
import com.rca.agent.model.RcaRequest;
import com.rca.agent.model.RcaResponse;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Remembers recent analyses so the same request sent again soon after (a double submit, a retry, a
 * second person pasting the same logs) gets the earlier answer instead of another LLM call.
 *
 * <p>Two requests are the same when their issue description, log content, repository, branch and
 * time window are all equal. Requests that read a log file from disk are never cached, since the
 * file may have changed. A request that arrives while the same one is still being analyzed waits
 * for that analysis and shares its answer. Failed analyses are not kept.
 *
 * <p>Entries live for {@code rca.analysis-cache.ttl} ({@code RCA_ANALYSIS_CACHE_TTL}, default 10
 * minutes; {@code 0} turns the cache off), and at most {@code rca.analysis-cache.max-entries} are
 * kept, least recently used dropped first. Requests are kept only as a SHA-256 hash.
 */
@Component
public class AnalysisCache {

  private final Duration ttl;
  private final int maxEntries;
  private final Clock clock;
  private final MeterRegistry meterRegistry;

  /** Cached answers by request hash, least recently used first. Guarded by {@code this}. */
  private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);

  /** Analyses running now, by request hash. */
  private final Map<String, CompletableFuture<RcaResponse>> running = new ConcurrentHashMap<>();

  private record Entry(RcaResponse response, Instant expires) {}

  /**
   * Creates the cache from the service settings.
   *
   * @param properties the service settings
   * @param meterRegistry where hit and miss counts go
   */
  @Autowired
  public AnalysisCache(RcaProperties properties, MeterRegistry meterRegistry) {
    this(
        properties.getAnalysisCache().getTtl(),
        properties.getAnalysisCache().getMaxEntries(),
        Clock.systemUTC(),
        meterRegistry);
  }

  AnalysisCache(Duration ttl, int maxEntries, Clock clock, MeterRegistry meterRegistry) {
    this.ttl = ttl == null ? Duration.ZERO : ttl;
    this.maxEntries = Math.max(1, maxEntries);
    this.clock = clock;
    this.meterRegistry = meterRegistry;
  }

  /**
   * A cache that keeps nothing.
   *
   * @return a cache that always runs the analysis
   */
  public static AnalysisCache disabled() {
    return new AnalysisCache(Duration.ZERO, 1, Clock.systemUTC(), new SimpleMeterRegistry());
  }

  /**
   * Whether answers are kept at all.
   *
   * @return {@code false} when the time to live is zero or less
   */
  public boolean isEnabled() {
    return ttl.isPositive();
  }

  /**
   * Returns the cached answer for this request, or runs the analysis and keeps its answer.
   *
   * @param request the analysis request
   * @param stillValid whether a cached answer can still be given, such as whether its saved
   *     analysis still exists; one that can't is analyzed again
   * @param analysis runs the analysis
   * @return the answer
   */
  public RcaResponse getOrAnalyze(
      RcaRequest request, Predicate<RcaResponse> stillValid, Supplier<RcaResponse> analysis) {
    if (!isEnabled() || !cacheable(request)) return analysis.get();
    String key = key(request);

    RcaResponse cached = lookup(key, stillValid);
    if (cached != null) {
      count("hit");
      return cached;
    }

    CompletableFuture<RcaResponse> mine = new CompletableFuture<>();
    CompletableFuture<RcaResponse> earlier = running.putIfAbsent(key, mine);
    if (earlier != null) {
      count("shared");
      return join(earlier);
    }
    count("miss");
    try {
      RcaResponse response = analysis.get();
      store(key, response);
      mine.complete(response);
      return response;
    } catch (RuntimeException | Error e) {
      mine.completeExceptionally(e);
      throw e;
    } finally {
      running.remove(key, mine);
    }
  }

  /** Drops every cached answer. */
  public synchronized void clear() {
    entries.clear();
  }

  /**
   * How many answers are cached now, expired ones not yet dropped included.
   *
   * @return the number of entries
   */
  public synchronized int size() {
    return entries.size();
  }

  private synchronized RcaResponse lookup(String key, Predicate<RcaResponse> stillValid) {
    Entry entry = entries.get(key);
    if (entry == null) return null;
    if (!clock.instant().isBefore(entry.expires()) || !stillValid.test(entry.response())) {
      entries.remove(key);
      return null;
    }
    return entry.response();
  }

  private synchronized void store(String key, RcaResponse response) {
    if (response == null) return;
    Instant now = clock.instant();
    entries.values().removeIf(e -> !now.isBefore(e.expires()));
    entries.put(key, new Entry(response, now.plus(ttl)));
    Iterator<String> oldest = entries.keySet().iterator();
    while (entries.size() > maxEntries && oldest.hasNext()) {
      oldest.next();
      oldest.remove();
    }
  }

  private void count(String result) {
    meterRegistry.counter("rca.analysis.cache", "result", result).increment();
  }

  private static RcaResponse join(CompletableFuture<RcaResponse> future) {
    try {
      return future.join();
    } catch (CompletionException e) {
      if (e.getCause() instanceof RuntimeException runtime) throw runtime;
      if (e.getCause() instanceof Error error) throw error;
      throw e;
    }
  }

  private static boolean cacheable(RcaRequest request) {
    return request.logFilePath() == null || request.logFilePath().isBlank();
  }

  /** A hash of everything that changes an analysis, each part length-prefixed. */
  static String key(RcaRequest request) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      update(digest, request.issueDescription());
      update(digest, request.logContent());
      update(digest, request.repoPath());
      update(digest, request.branch());
      update(digest, request.timeWindow());
      return HexFormat.of().formatHex(digest.digest());
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }

  private static void update(MessageDigest digest, String part) {
    if (part == null) {
      digest.update("-1:".getBytes(StandardCharsets.US_ASCII));
      return;
    }
    byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
    digest.update((bytes.length + ":").getBytes(StandardCharsets.US_ASCII));
    digest.update(bytes);
  }
}
