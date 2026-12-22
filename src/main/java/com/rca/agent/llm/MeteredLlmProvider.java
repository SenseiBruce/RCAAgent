package com.rca.agent.llm;

import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Records every call to the LLM provider it wraps, for {@code /actuator/prometheus}.
 *
 * <ul>
 *   <li>{@code rca.llm.requests} (tags {@code provider}, {@code outcome} {@code success} or {@code
 *       error}, {@code error} the exception's class or {@code none}) counts calls.
 *   <li>{@code rca.llm.duration} (tags {@code provider}, {@code outcome}) times them.
 *   <li>{@code rca.llm.prompt.chars} and {@code rca.llm.response.chars} (tag {@code provider})
 *       record how long prompts and answers are, in characters.
 *   <li>{@code rca.llm.in.flight} (tag {@code provider}) is the number of calls waiting on the
 *       provider right now.
 * </ul>
 *
 * <p>Analyses, chat replies, fixes and evaluation cases all go through the same provider, so these
 * cover every LLM call the service makes. Prompts and answers are never recorded, only their size.
 */
public class MeteredLlmProvider implements LlmProvider {

  static final String UNKNOWN = "unknown";

  private final LlmProvider delegate;
  private final MeterRegistry registry;
  private final Map<String, AtomicInteger> inFlight = new ConcurrentHashMap<>();

  /**
   * Wraps a provider.
   *
   * @param delegate the provider that makes the calls
   * @param registry where the meters go
   */
  public MeteredLlmProvider(LlmProvider delegate, MeterRegistry registry) {
    this.delegate = delegate;
    this.registry = registry;
  }

  @Override
  public String analyze(String prompt) {
    String provider = providerTag();
    summary("rca.llm.prompt.chars", "Size of prompts sent to the LLM", provider)
        .record(prompt == null ? 0 : prompt.length());
    AtomicInteger waiting = inFlight(provider);
    waiting.incrementAndGet();
    long start = System.nanoTime();
    String outcome = "error";
    String error = "none";
    try {
      String response = delegate.analyze(prompt);
      outcome = "success";
      summary("rca.llm.response.chars", "Size of answers from the LLM", provider)
          .record(response == null ? 0 : response.length());
      return response;
    } catch (RuntimeException | Error e) {
      error = errorTag(e);
      throw e;
    } finally {
      waiting.decrementAndGet();
      Timer.builder("rca.llm.duration")
          .description("Time each LLM call took")
          .tags("provider", provider, "outcome", outcome)
          .register(registry)
          .record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
      registry
          .counter("rca.llm.requests", "provider", provider, "outcome", outcome, "error", error)
          .increment();
    }
  }

  @Override
  public String name() {
    return delegate.name();
  }

  /** The wrapped provider. */
  public LlmProvider delegate() {
    return delegate;
  }

  private String providerTag() {
    String name = delegate.name();
    return name == null || name.isBlank() ? UNKNOWN : name;
  }

  private DistributionSummary summary(String meter, String description, String provider) {
    return DistributionSummary.builder(meter)
        .description(description)
        .baseUnit("chars")
        .tag("provider", provider)
        .register(registry);
  }

  private AtomicInteger inFlight(String provider) {
    return inFlight.computeIfAbsent(
        provider,
        key -> {
          AtomicInteger count = new AtomicInteger();
          Gauge.builder("rca.llm.in.flight", count, AtomicInteger::get)
              .description("LLM calls waiting on the provider")
              .tag("provider", key)
              .register(registry);
          return count;
        });
  }

  /** The exception's class name, which is a short, fixed set, never its message. */
  static String errorTag(Throwable e) {
    String name = e.getClass().getSimpleName();
    return name.isEmpty() ? e.getClass().getName() : name;
  }
}
