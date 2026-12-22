package com.rca.agent.config;

import com.rca.agent.llm.LlmProvider;
import com.rca.agent.llm.MeteredLlmProvider;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wraps the active LLM provider in a {@link MeteredLlmProvider}, so every LLM call shows up in
 * {@code /actuator/prometheus} without each caller timing it.
 */
@Configuration(proxyBeanMethods = false)
public class LlmMetricsConfig {

  /**
   * Wraps each {@link LlmProvider} bean once it is ready.
   *
   * @param registry the meter registry, looked up when a provider is wrapped
   * @return the post-processor
   */
  @Bean
  static BeanPostProcessor llmMetricsPostProcessor(ObjectProvider<MeterRegistry> registry) {
    return new LlmMetricsPostProcessor(registry);
  }

  /** Wraps {@link LlmProvider} beans; leaves every other bean as it is. */
  static final class LlmMetricsPostProcessor implements BeanPostProcessor {

    private final ObjectProvider<MeterRegistry> registry;

    LlmMetricsPostProcessor(ObjectProvider<MeterRegistry> registry) {
      this.registry = registry;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
      if (!(bean instanceof LlmProvider provider) || bean instanceof MeteredLlmProvider) {
        return bean;
      }
      MeterRegistry meters = registry.getIfAvailable();
      return meters == null ? bean : new MeteredLlmProvider(provider, meters);
    }
  }
}
