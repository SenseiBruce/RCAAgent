package com.rca.agent.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class MeteredLlmProviderTest {

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  /** A provider that answers with a fixed text, or throws, and can look at the gauge meanwhile. */
  private static final class StubProvider implements LlmProvider {
    String name = "stub";
    String answer = "{\"rootCause\":\"x\"}";
    RuntimeException failure;
    Runnable during = () -> {};

    @Override
    public String analyze(String prompt) {
      during.run();
      if (failure != null) throw failure;
      return answer;
    }

    @Override
    public String name() {
      return name;
    }
  }

  private double requests(String provider, String outcome, String error) {
    Counter counter =
        meters
            .find("rca.llm.requests")
            .tags("provider", provider, "outcome", outcome, "error", error)
            .counter();
    return counter == null ? 0 : counter.count();
  }

  @Test
  void successfulCall_isCountedTimedAndSized() {
    StubProvider stub = new StubProvider();
    MeteredLlmProvider provider = new MeteredLlmProvider(stub, meters);

    assertThat(provider.analyze("12345")).isEqualTo(stub.answer);
    provider.analyze("123");

    assertThat(requests("stub", "success", "none")).isEqualTo(2);
    Timer timer = meters.find("rca.llm.duration").tags("provider", "stub").timer();
    assertThat(timer).isNotNull();
    assertThat(timer.count()).isEqualTo(2);
    DistributionSummary prompts =
        meters.find("rca.llm.prompt.chars").tags("provider", "stub").summary();
    assertThat(prompts.count()).isEqualTo(2);
    assertThat(prompts.totalAmount()).isEqualTo(8);
    DistributionSummary answers =
        meters.find("rca.llm.response.chars").tags("provider", "stub").summary();
    assertThat(answers.totalAmount()).isEqualTo(2.0 * stub.answer.length());
  }

  @Test
  void failedCall_isCountedWithTheErrorClassAndRethrown() {
    StubProvider stub = new StubProvider();
    stub.failure = new IllegalStateException("401 from provider, key sk-secret");
    MeteredLlmProvider provider = new MeteredLlmProvider(stub, meters);

    assertThatThrownBy(() -> provider.analyze("prompt")).isSameAs(stub.failure);

    assertThat(requests("stub", "error", "IllegalStateException")).isEqualTo(1);
    assertThat(meters.find("rca.llm.duration").tags("outcome", "error").timer().count())
        .isEqualTo(1);
    assertThat(meters.find("rca.llm.response.chars").summary()).isNull();
    assertThat(meters.getMeters().toString()).doesNotContain("sk-secret");
  }

  @Test
  void inFlight_countsCallsWaitingOnTheProvider() {
    StubProvider stub = new StubProvider();
    MeteredLlmProvider provider = new MeteredLlmProvider(stub, meters);
    AtomicReference<Double> seen = new AtomicReference<>();
    stub.during = () -> seen.set(meters.find("rca.llm.in.flight").gauge().value());

    provider.analyze("prompt");

    assertThat(seen.get()).isEqualTo(1.0);
    assertThat(meters.find("rca.llm.in.flight").tags("provider", "stub").gauge().value()).isZero();
  }

  @Test
  void nameAndDelegate_comeFromTheWrappedProvider() {
    StubProvider stub = new StubProvider();
    MeteredLlmProvider provider = new MeteredLlmProvider(stub, meters);

    assertThat(provider.name()).isEqualTo("stub");
    assertThat(provider.delegate()).isSameAs(stub);
  }

  @Test
  void providerWithoutAName_isTaggedUnknown() {
    StubProvider stub = new StubProvider();
    stub.name = null;
    MeteredLlmProvider provider = new MeteredLlmProvider(stub, meters);

    provider.analyze(null);

    assertThat(requests("unknown", "success", "none")).isEqualTo(1);
    assertThat(meters.find("rca.llm.prompt.chars").summary().totalAmount()).isZero();
  }

  @Test
  void anonymousExceptionClass_usesItsFullName() {
    RuntimeException anonymous = new RuntimeException() {};

    assertThat(MeteredLlmProvider.errorTag(anonymous)).contains("MeteredLlmProviderTest");
    assertThat(MeteredLlmProvider.errorTag(new IllegalArgumentException()))
        .isEqualTo("IllegalArgumentException");
  }
}
