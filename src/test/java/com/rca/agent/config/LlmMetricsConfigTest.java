package com.rca.agent.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.rca.agent.llm.LlmProvider;
import com.rca.agent.llm.MeteredLlmProvider;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class LlmMetricsConfigTest {

  private static LlmProvider stub() {
    return new LlmProvider() {
      @Override
      public String analyze(String prompt) {
        return "{}";
      }

      @Override
      public String name() {
        return "stub";
      }
    };
  }

  @Test
  void llmProviderBean_isWrappedAndCallsAreRecorded() {
    new ApplicationContextRunner()
        .withUserConfiguration(LlmMetricsConfig.class)
        .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
        .withBean(LlmProvider.class, LlmMetricsConfigTest::stub)
        .run(
            context -> {
              LlmProvider provider = context.getBean(LlmProvider.class);
              assertThat(provider).isInstanceOf(MeteredLlmProvider.class);
              assertThat(provider.name()).isEqualTo("stub");

              provider.analyze("prompt");

              MeterRegistry meters = context.getBean(MeterRegistry.class);
              assertThat(meters.find("rca.llm.requests").tags("provider", "stub").counter())
                  .isNotNull();
            });
  }

  @Test
  void otherBeans_andAlreadyWrappedProviders_areLeftAlone() {
    MeterRegistry meters = new SimpleMeterRegistry();
    DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
    beans.registerSingleton("meters", meters);
    BeanPostProcessor processor =
        LlmMetricsConfig.llmMetricsPostProcessor(beans.getBeanProvider(MeterRegistry.class));
    Object other = "not a provider";
    MeteredLlmProvider wrapped = new MeteredLlmProvider(stub(), meters);

    assertThat(processor.postProcessAfterInitialization(other, "other")).isSameAs(other);
    assertThat(processor.postProcessAfterInitialization(wrapped, "llm")).isSameAs(wrapped);
    assertThat(processor.postProcessAfterInitialization(stub(), "llm"))
        .isInstanceOf(MeteredLlmProvider.class);
  }

  @Test
  void withoutAMeterRegistry_theProviderIsNotWrapped() {
    new ApplicationContextRunner()
        .withUserConfiguration(LlmMetricsConfig.class)
        .withBean(LlmProvider.class, LlmMetricsConfigTest::stub)
        .run(
            context -> {
              LlmProvider provider = context.getBean(LlmProvider.class);
              assertThat(provider).isNotInstanceOf(MeteredLlmProvider.class);
            });
  }
}
