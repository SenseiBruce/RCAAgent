package com.rca.agent.ratelimit;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Answers {@code 429 Too Many Requests}, with {@code Retry-After}, when a client makes more of the
 * requests that call the LLM than {@code RCA_RATE_LIMIT_PER_MINUTE} allows. Every limited request
 * gets {@code X-RateLimit-Limit} and {@code X-RateLimit-Remaining} headers.
 *
 * <p>Limited: {@code POST /api/v1/rca/analyze}, {@code /analyze/github-run}, {@code /chat} and
 * {@code /fix}. Alert webhooks are not limited here; repeats of the same alert are already skipped.
 */
public class RateLimitFilter extends OncePerRequestFilter {

  /** Paths whose {@code POST} requests are counted. */
  static final Set<String> LIMITED_PATHS =
      Set.of(
          "/api/v1/rca/analyze",
          "/api/v1/rca/analyze/github-run",
          "/api/v1/rca/chat",
          "/api/v1/rca/fix");

  private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);

  private final RateLimiter limiter;
  private final boolean trustForwardedFor;
  private final MeterRegistry meterRegistry;

  /**
   * Creates the filter.
   *
   * @param limiter the per-client limiter, or {@code null} to let every request through
   * @param trustForwardedFor whether the client is the last {@code X-Forwarded-For} address
   * @param meterRegistry where refusals are counted; may be {@code null}
   */
  public RateLimitFilter(
      RateLimiter limiter, boolean trustForwardedFor, MeterRegistry meterRegistry) {
    this.limiter = limiter;
    this.trustForwardedFor = trustForwardedFor;
    this.meterRegistry = meterRegistry;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return limiter == null
        || !"POST".equalsIgnoreCase(request.getMethod())
        || !LIMITED_PATHS.contains(path(request));
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String client = clientOf(request);
    RateLimiter.Decision decision = limiter.tryAcquire(client);
    response.setHeader("X-RateLimit-Limit", String.valueOf(limiter.requestsPerMinute()));
    response.setHeader("X-RateLimit-Remaining", String.valueOf(decision.remaining()));
    if (decision.allowed()) {
      chain.doFilter(request, response);
      return;
    }
    String path = path(request);
    log.warn("Rate limit reached for {} on {}", client, path);
    if (meterRegistry != null) {
      meterRegistry.counter("rca.ratelimit.rejected", "path", path).increment();
    }
    response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
    response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(decision.retryAfterSeconds()));
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
    response.getWriter().write(body(decision.retryAfterSeconds()));
  }

  /**
   * Returns who made the request: the last {@code X-Forwarded-For} address when that is trusted and
   * present, which is the one the load balancer added, otherwise the connection's address.
   */
  String clientOf(HttpServletRequest request) {
    if (trustForwardedFor) {
      String forwarded = request.getHeader("X-Forwarded-For");
      if (forwarded != null) {
        String[] hops = forwarded.split(",");
        for (int i = hops.length - 1; i >= 0; i--) {
          String hop = hops[i].strip();
          if (!hop.isEmpty()) return hop;
        }
      }
    }
    String remote = request.getRemoteAddr();
    return remote == null ? "unknown" : remote;
  }

  private static String path(HttpServletRequest request) {
    String uri = request.getRequestURI();
    String context = request.getContextPath();
    if (uri == null) return "";
    if (context != null && !context.isEmpty() && uri.startsWith(context)) {
      uri = uri.substring(context.length());
    }
    return uri.length() > 1 && uri.endsWith("/") ? uri.substring(0, uri.length() - 1) : uri;
  }

  private static String body(long retryAfterSeconds) {
    return "{\"error\":\"Too many requests; try again in "
        + retryAfterSeconds
        + (retryAfterSeconds == 1 ? " second" : " seconds")
        + "\",\"code\":\"RateLimited\",\"timestamp\":\""
        + Instant.now()
        + "\"}";
  }
}
