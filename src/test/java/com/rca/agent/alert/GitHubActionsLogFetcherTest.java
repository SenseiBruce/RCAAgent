package com.rca.agent.alert;

import static org.assertj.core.api.Assertions.assertThat;

import com.rca.agent.config.RcaProperties;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class GitHubActionsLogFetcherTest {

  private MockWebServer server;
  private RcaProperties properties;
  private GitHubActionsLogFetcher fetcher;
  private final AlertEvent.WorkflowRun run = new AlertEvent.WorkflowRun("acme/shop", 99L);

  @BeforeEach
  void setUp() throws Exception {
    server = new MockWebServer();
    server.start();
    properties = new RcaProperties();
    properties.getGit().setGithubToken("token-123");
    properties.getAlerts().getGithub().setApiUrl(server.url("/").toString());
    properties.getAlerts().getGithub().setMaxLogLines(3);
    fetcher = new GitHubActionsLogFetcher(properties);
  }

  @AfterEach
  void tearDown() throws Exception {
    server.shutdown();
  }

  @Test
  void fetchesTailOfFailedJobsOnly() throws Exception {
    server.enqueue(
        new MockResponse()
            .setBody(
                """
                {"jobs":[
                  {"id":1,"name":"lint","conclusion":"success"},
                  {"id":2,"name":"test","conclusion":"failure"}
                ]}
                """));
    server.enqueue(
        new MockResponse()
            .setBody(
                "2026-12-13T10:00:00.1Z setup\n"
                    + "2026-12-13T10:00:01.1Z running tests\n"
                    + "2026-12-13T10:00:02.1Z at com.acme.UserService.login(UserService.java:42)\n"
                    + "2026-12-13T10:00:03.1Z ##[error]Process completed with exit code 1."));

    String logs = fetcher.fetchFailedJobLogs(run);

    assertThat(logs)
        .isEqualTo(
            "=== Failed job: test ===\n"
                + "2026-12-13T10:00:01.1Z running tests\n"
                + "2026-12-13T10:00:02.1Z at com.acme.UserService.login(UserService.java:42)\n"
                + "2026-12-13T10:00:03.1Z ERROR Process completed with exit code 1.");

    RecordedRequest jobs = server.takeRequest();
    assertThat(jobs.getPath())
        .isEqualTo("/repos/acme/shop/actions/runs/99/jobs?filter=latest&per_page=100");
    assertThat(jobs.getHeader("Authorization")).isEqualTo("Bearer token-123");
    assertThat(server.takeRequest().getPath()).isEqualTo("/repos/acme/shop/actions/jobs/2/logs");
  }

  @Test
  void noFailedJobs_returnsNull() {
    server.enqueue(
        new MockResponse().setBody("{\"jobs\":[{\"id\":1,\"conclusion\":\"success\"}]}"));
    assertThat(fetcher.fetchFailedJobLogs(run)).isNull();
  }

  @Test
  void apiError_returnsNull() {
    server.enqueue(new MockResponse().setResponseCode(403));
    assertThat(fetcher.fetchFailedJobLogs(run)).isNull();
  }

  @Test
  void withoutTokenOrWhenDisabled_makesNoCalls() {
    properties.getGit().setGithubToken("");
    assertThat(fetcher.fetchFailedJobLogs(run)).isNull();
    properties.getGit().setGithubToken("token");
    properties.getAlerts().getGithub().setFetchLogs(false);
    assertThat(fetcher.fetchFailedJobLogs(run)).isNull();
    assertThat(fetcher.fetchFailedJobLogs(null)).isNull();
    assertThat(server.getRequestCount()).isZero();
  }

  @Test
  void tail_keepsShortLogsWhole() {
    assertThat(GitHubActionsLogFetcher.tail("a\r\nb", 10)).isEqualTo("a\nb");
  }
}
