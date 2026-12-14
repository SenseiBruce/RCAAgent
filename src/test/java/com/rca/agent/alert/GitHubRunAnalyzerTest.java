package com.rca.agent.alert;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.rca.agent.config.RcaProperties;
import com.rca.agent.model.RcaRequest;
import com.rca.agent.model.RcaResponse;
import com.rca.agent.service.RcaService;
import java.time.Instant;
import java.util.List;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class GitHubRunAnalyzerTest {

  private static final String FAILED_RUN =
      """
      {"id":77,"name":"CI","status":"completed","conclusion":"failure",
       "head_branch":"main","head_sha":"0123456789abcdef","run_number":12,
       "display_title":"Fix login","html_url":"https://github.com/acme/shop/actions/runs/77",
       "run_started_at":"2026-12-13T10:00:00Z","updated_at":"2026-12-13T10:05:00Z",
       "repository":{"full_name":"acme/shop","html_url":"https://github.com/acme/shop"},
       "head_repository":{"full_name":"acme/shop","html_url":"https://github.com/acme/shop"}}
      """;

  private MockWebServer server;
  private RcaProperties properties;
  private RcaService rcaService;
  private GitHubRunAnalyzer analyzer;
  private String host;
  private final RcaResponse result =
      new RcaResponse("cause", "HIGH", List.of(), List.of(), List.of(), List.of(), Instant.now());

  @BeforeEach
  void setUp() throws Exception {
    server = new MockWebServer();
    server.start();
    properties = new RcaProperties();
    properties.getGit().setGithubToken("token-123");
    properties.getAlerts().getGithub().setApiUrl(server.url("/api/v3").toString());
    host = server.getHostName() + ":" + server.getPort();
    rcaService = mock(RcaService.class);
    analyzer =
        new GitHubRunAnalyzer(properties, new GitHubActionsLogFetcher(properties), rcaService);
  }

  @AfterEach
  void tearDown() throws Exception {
    server.shutdown();
  }

  private String runUrl(String path) {
    return "https://" + host + path;
  }

  @Test
  void failedRun_isAnalyzedWithItsLogsAndSaved() throws Exception {
    String run = FAILED_RUN.replace("https://github.com", "https://" + host);
    server.enqueue(new MockResponse().setBody(run));
    server.enqueue(
        new MockResponse()
            .setBody("{\"jobs\":[{\"id\":5,\"name\":\"test\",\"conclusion\":\"failure\"}]}"));
    server.enqueue(new MockResponse().setBody("2026-12-13T10:04:00Z ##[error]Tests failed"));
    when(rcaService.analyze(any(), eq("github-actions"))).thenReturn(result);

    RcaResponse response = analyzer.analyze(runUrl("/acme/shop/actions/runs/77/job/5"));

    assertThat(response).isSameAs(result);
    RecordedRequest first = server.takeRequest();
    assertThat(first.getPath()).isEqualTo("/api/v3/repos/acme/shop/actions/runs/77");
    assertThat(first.getHeader("Authorization")).isEqualTo("Bearer token-123");
    ArgumentCaptor<RcaRequest> request = ArgumentCaptor.forClass(RcaRequest.class);
    verify(rcaService).analyze(request.capture(), eq("github-actions"));
    assertThat(request.getValue().issueDescription())
        .startsWith("GitHub Actions workflow 'CI' failure in acme/shop on branch main");
    assertThat(request.getValue().logContent()).contains("ERROR Tests failed");
    assertThat(request.getValue().repoPath()).isEqualTo("https://" + host + "/acme/shop.git");
    assertThat(request.getValue().branch()).isEqualTo("main");
  }

  @Test
  void runThatSucceeded_isRefused() {
    server.enqueue(new MockResponse().setBody(FAILED_RUN.replace("\"failure\"", "\"success\"")));

    assertThatThrownBy(() -> analyzer.analyze(runUrl("/acme/shop/actions/runs/77")))
        .isInstanceOfSatisfying(
            GitHubRunException.class,
            e -> {
              assertThat(e.reason()).isEqualTo(GitHubRunException.Reason.DID_NOT_FAIL);
              assertThat(e.getMessage()).contains("'success'");
            });
    verify(rcaService, never()).analyze(any(), any());
  }

  @Test
  void runStillGoing_isRefused() {
    server.enqueue(
        new MockResponse()
            .setBody(
                FAILED_RUN
                    .replace("\"completed\"", "\"in_progress\"")
                    .replace("\"failure\"", "null")));

    assertThatThrownBy(() -> analyzer.analyze(runUrl("/acme/shop/actions/runs/77")))
        .isInstanceOfSatisfying(
            GitHubRunException.class,
            e -> assertThat(e.reason()).isEqualTo(GitHubRunException.Reason.NOT_FINISHED));
  }

  @Test
  void missingRun_isNotFound_andOtherErrorsAreGitHubErrors() {
    server.enqueue(new MockResponse().setResponseCode(404));
    server.enqueue(new MockResponse().setResponseCode(500));

    assertThatThrownBy(() -> analyzer.analyze(runUrl("/acme/shop/actions/runs/77")))
        .isInstanceOfSatisfying(
            GitHubRunException.class,
            e -> {
              assertThat(e.reason()).isEqualTo(GitHubRunException.Reason.NOT_FOUND);
              assertThat(e.getMessage()).contains("GITHUB_TOKEN");
            });
    assertThatThrownBy(() -> analyzer.analyze(runUrl("/acme/shop/actions/runs/77")))
        .isInstanceOfSatisfying(
            GitHubRunException.class,
            e -> assertThat(e.reason()).isEqualTo(GitHubRunException.Reason.GITHUB_ERROR));
  }

  @Test
  void rateLimit_isAGitHubError_notAMissingRun() {
    server.enqueue(new MockResponse().setResponseCode(403).addHeader("x-ratelimit-remaining", "0"));
    server.enqueue(new MockResponse().setResponseCode(403).addHeader("retry-after", "60"));
    server.enqueue(new MockResponse().setResponseCode(429));

    for (int i = 0; i < 3; i++) {
      assertThatThrownBy(() -> analyzer.analyze(runUrl("/acme/shop/actions/runs/77")))
          .isInstanceOfSatisfying(
              GitHubRunException.class,
              e -> {
                assertThat(e.reason()).isEqualTo(GitHubRunException.Reason.GITHUB_ERROR);
                assertThat(e.getMessage()).contains("limiting requests");
              });
    }
  }

  @Test
  void attemptLink_readsThatAttemptAndItsJobs() throws Exception {
    String run = FAILED_RUN.replace("https://github.com", "https://" + host);
    server.enqueue(new MockResponse().setBody(run));
    server.enqueue(
        new MockResponse()
            .setBody("{\"jobs\":[{\"id\":5,\"name\":\"test\",\"conclusion\":\"failure\"}]}"));
    server.enqueue(new MockResponse().setBody("2026-12-13T10:04:00Z ##[error]Tests failed"));
    when(rcaService.analyze(any(), eq("github-actions"))).thenReturn(result);

    analyzer.analyze(runUrl("/acme/shop/actions/runs/77/attempts/1"));

    assertThat(server.takeRequest().getPath())
        .isEqualTo("/api/v3/repos/acme/shop/actions/runs/77/attempts/1");
    assertThat(server.takeRequest().getPath())
        .isEqualTo("/api/v3/repos/acme/shop/actions/runs/77/attempts/1/jobs?per_page=100");
  }

  @Test
  void withoutToken_readsPublicRunWithoutAuthorization() throws Exception {
    properties.getGit().setGithubToken("");
    server.enqueue(new MockResponse().setBody(FAILED_RUN));
    when(rcaService.analyze(any(), any())).thenReturn(result);

    analyzer.analyze(runUrl("/acme/shop/actions/runs/77"));

    assertThat(server.takeRequest().getHeader("Authorization")).isNull();
    assertThat(server.getRequestCount()).isEqualTo(1);
  }

  @Test
  void linkElsewhere_isRefusedBeforeAnyCall() {
    assertThatThrownBy(() -> analyzer.analyze("https://evil.example.com/acme/shop/actions/runs/77"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining(host);
    assertThat(server.getRequestCount()).isZero();
  }

  @Test
  void parseRunUrl_acceptsRunLinksOnly() {
    assertThat(
            GitHubRunAnalyzer.parseRunUrl(
                "https://github.com/acme/shop/actions/runs/123", "github.com"))
        .contains(new GitHubRunAnalyzer.RunRef("acme/shop", 123));
    assertThat(
            GitHubRunAnalyzer.parseRunUrl(
                " https://GitHub.com/acme/shop.web/actions/runs/9/attempts/2?pr=4#x ",
                "github.com"))
        .contains(new GitHubRunAnalyzer.RunRef("acme/shop.web", 9, 2));
    for (String bad :
        List.of(
            "http://github.com/acme/shop/actions/runs/123",
            "https://user@github.com/acme/shop/actions/runs/123",
            "https://github.com.evil.com/acme/shop/actions/runs/123",
            "https://github.com/acme/shop/actions/runs/0",
            "https://github.com/acme/shop/actions/runs/5/attempts/0",
            "https://github.com/acme/shop/actions/runs/abc",
            "https://github.com/acme/shop/pull/123",
            "https://github.com/acme/../shop/actions/runs/1",
            "https://github.com/../shop/actions/runs/1",
            "https://github.com/acme/shop/actions/runs/99999999999999999999",
            "not a link")) {
      assertThat(GitHubRunAnalyzer.parseRunUrl(bad, "github.com")).as(bad).isEmpty();
    }
    assertThat(GitHubRunAnalyzer.parseRunUrl(null, "github.com")).isEmpty();
  }

  @Test
  void findRunLink_picksTheFirstRunOnTheConfiguredGitHub() {
    String run = "https://" + host + "/acme/shop/actions/runs/77";
    assertThat(analyzer.findRunLink("see " + run + ".")).contains(run);
    assertThat(analyzer.findRunLink("(" + run + "/job/5)")).contains(run + "/job/5");
    assertThat(
            analyzer.findRunLink(
                "first https://elsewhere.example.com/a/b/actions/runs/1 then **" + run + "**"))
        .contains(run);
    assertThat(analyzer.findRunLink("no link here")).isEmpty();
    assertThat(analyzer.findRunLink("https://" + host + "/acme/shop/pull/3")).isEmpty();
    assertThat(analyzer.findRunLink(null)).isEmpty();
  }

  @Test
  void webHost_mapsApiAddressToWebHost() {
    assertThat(GitHubRunAnalyzer.webHost("https://api.github.com")).isEqualTo("github.com");
    assertThat(GitHubRunAnalyzer.webHost("https://GHE.example.com/api/v3"))
        .isEqualTo("ghe.example.com");
  }
}
