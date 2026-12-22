package com.rca.agent.ratelimit;

import com.rca.agent.config.RcaProperties;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers {@link RateLimitFilter}; it lets every request through while {@code
 * RCA_RATE_LIMIT_PER_MINUTE} is zero.
 */
@Configuration
public class RateLimitConfig {

  private static final Logger log = LoggerFactory.getLogger(RateLimitConfig.class);

  /**
   * Registers the filter.
   *
   * @param properties the service's settings
   * @param meterRegistry where refusals are counted, if metrics are on
   * @return the filter's registration
   */
  @Bean
  public FilterRegistrationBean<RateLimitFilter> rateLimitFilter(
      RcaProperties properties, ObjectProvider<MeterRegistry> meterRegistry) {
    RcaProperties.RateLimitProperties settings = properties.getRateLimit();
    int perMinute = settings.getRequestsPerMinute();
    RateLimiter limiter = perMinute < 1 ? null : new RateLimiter(perMinute);
    MeterRegistry registry = meterRegistry.getIfAvailable();
    RateLimitFilter filter = new RateLimitFilter(limiter, settings.isTrustForwardedFor(), registry);
    FilterRegistrationBean<RateLimitFilter> registration = new FilterRegistrationBean<>(filter);
    registration.setName("rateLimitFilter");
    registration.addUrlPatterns("/api/v1/rca/*");
    if (limiter != null) {
      log.info("Rate limit on: {} LLM requests per minute per client", perMinute);
    }
    return registration;
  }
}
