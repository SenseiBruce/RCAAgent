package com.rca.agent.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RateLimitFilterTest {

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  @Test
  void letsRequestsThroughUpToTheLimit_withHeaders() throws Exception {
    RateLimitFilter filter = new RateLimitFilter(new RateLimiter(2), false, meters);

    MockHttpServletResponse first = run(filter, post("/api/v1/rca/analyze", "10.0.0.1"));

    assertThat(first.getStatus()).isEqualTo(200);
    assertThat(first.getHeader("X-RateLimit-Limit")).isEqualTo("2");
    assertThat(first.getHeader("X-RateLimit-Remaining")).isEqualTo("1");
  }

  @Test
  void refusesOverTheLimit_with429AndRetryAfter() throws Exception {
    RateLimitFilter filter = new RateLimitFilter(new RateLimiter(1), false, meters);
    run(filter, post("/api/v1/rca/chat", "10.0.0.1"));

    MockFilterChain chain = new MockFilterChain();
    MockHttpServletResponse refused = new MockHttpServletResponse();
    filter.doFilter(post("/api/v1/rca/chat", "10.0.0.1"), refused, chain);

    assertThat(refused.getStatus()).isEqualTo(429);
    assertThat(chain.getRequest()).isNull();
    assertThat(refused.getHeader("Retry-After")).isEqualTo("60");
    assertThat(refused.getContentType()).startsWith("application/json");
    assertThat(refused.getContentAsString())
        .contains("\"code\":\"RateLimited\"")
        .contains("try again in 60 seconds");
    assertThat(meters.counter("rca.ratelimit.rejected", "path", "/api/v1/rca/chat").count())
        .isEqualTo(1.0);
  }

  @Test
  void countsEveryLimitedPathTogetherPerClient() throws Exception {
    RateLimitFilter filter = new RateLimitFilter(new RateLimiter(3), false, null);
    run(filter, post("/api/v1/rca/analyze", "10.0.0.1"));
    run(filter, post("/api/v1/rca/fix", "10.0.0.1"));
    run(filter, post("/api/v1/rca/analyze/github-run/", "10.0.0.1"));

    assertThat(run(filter, post("/api/v1/rca/chat", "10.0.0.1")).getStatus()).isEqualTo(429);
    assertThat(run(filter, post("/api/v1/rca/chat", "10.0.0.2")).getStatus()).isEqualTo(200);
  }

  @Test
  void leavesOtherRequestsAlone() throws Exception {
    RateLimitFilter filter = new RateLimitFilter(new RateLimiter(1), false, null);
    run(filter, post("/api/v1/rca/analyze", "10.0.0.1"));

    MockHttpServletRequest list = new MockHttpServletRequest("GET", "/api/v1/rca/analyses");
    list.setRemoteAddr("10.0.0.1");
    MockHttpServletResponse listed = run(filter, list);
    assertThat(listed.getStatus()).isEqualTo(200);
    assertThat(listed.getHeader("X-RateLimit-Limit")).isNull();

    MockHttpServletResponse webhook = run(filter, post("/api/v1/rca/webhooks/github", "10.0.0.1"));
    assertThat(webhook.getStatus()).isEqualTo(200);

    MockHttpServletResponse clearChat = run(filter, delete("/api/v1/rca/chat/abc", "10.0.0.1"));
    assertThat(clearChat.getStatus()).isEqualTo(200);
  }

  @Test
  void letsEverythingThroughWhenOff() throws Exception {
    RateLimitFilter filter = new RateLimitFilter(null, false, null);

    for (int i = 0; i < 5; i++) {
      MockHttpServletResponse response = run(filter, post("/api/v1/rca/analyze", "10.0.0.1"));
      assertThat(response.getStatus()).isEqualTo(200);
      assertThat(response.getHeader("X-RateLimit-Limit")).isNull();
    }
  }

  @Test
  void ignoresForwardedForUnlessTrusted() {
    MockHttpServletRequest request = post("/api/v1/rca/analyze", "10.0.0.9");
    request.addHeader("X-Forwarded-For", "1.2.3.4");

    assertThat(new RateLimitFilter(null, false, null).clientOf(request)).isEqualTo("10.0.0.9");
  }

  @Test
  void usesTheLastForwardedForAddressWhenTrusted() {
    RateLimitFilter filter = new RateLimitFilter(null, true, null);
    MockHttpServletRequest request = post("/api/v1/rca/analyze", "10.0.0.9");
    request.addHeader("X-Forwarded-For", "6.6.6.6, 203.0.113.7 ,");

    assertThat(filter.clientOf(request)).isEqualTo("203.0.113.7");
    assertThat(filter.clientOf(post("/api/v1/rca/analyze", "10.0.0.9"))).isEqualTo("10.0.0.9");
  }

  @Test
  void spoofedForwardedForDoesNotDodgeTheLimitBehindAProxy() throws Exception {
    RateLimitFilter filter = new RateLimitFilter(new RateLimiter(1), true, null);
    MockHttpServletRequest first = post("/api/v1/rca/analyze", "10.0.0.9");
    first.addHeader("X-Forwarded-For", "1.1.1.1, 203.0.113.7");
    MockHttpServletRequest second = post("/api/v1/rca/analyze", "10.0.0.9");
    second.addHeader("X-Forwarded-For", "2.2.2.2, 203.0.113.7");

    assertThat(run(filter, first).getStatus()).isEqualTo(200);
    assertThat(run(filter, second).getStatus()).isEqualTo(429);
  }

  private static MockHttpServletResponse run(RateLimitFilter filter, MockHttpServletRequest request)
      throws Exception {
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter.doFilter(request, response, new MockFilterChain());
    return response;
  }

  private static MockHttpServletRequest post(String path, String remoteAddr) {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
    request.setRemoteAddr(remoteAddr);
    return request;
  }

  private static MockHttpServletRequest delete(String path, String remoteAddr) {
    MockHttpServletRequest request = new MockHttpServletRequest("DELETE", path);
    request.setRemoteAddr(remoteAddr);
    return request;
  }
}
