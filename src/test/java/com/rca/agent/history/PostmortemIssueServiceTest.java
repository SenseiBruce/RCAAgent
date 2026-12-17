package com.rca.agent.history;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rca.agent.config.RcaProperties;
import com.rca.agent.history.PostmortemIssueException.Reason;
import com.rca.agent.model.RcaRequest;
import com.rca.agent.model.RcaResponse;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PostmortemIssueServiceTest {

  private static final Instant NOW = Instant.parse("2026-12-14T09:00:00Z");
  private static final String CREATED =
      "{\"number\":12,\"html_url\":\"https://github.com/acme/shop/issues/12\"}";

  private MockWebServer server;
  private RcaProperties properties;
  private AnalysisHistoryService history;
  private PostmortemIssueService service;
  private final ObjectMapper mapper = new ObjectMapper();

  @BeforeEach
  void setUp() throws Exception {
    server = new MockWebServer();
    server.start();
    properties = new RcaProperties();
    properties.getAlerts().getGithub().setApiUrl(server.url("/").toString());
    history = new AnalysisHistoryService(properties.getHistory(), Clock.fixed(NOW, ZoneOffset.UTC));
    service =
        new PostmortemIssueService(
            history, properties, HttpClient.newHttpClient(), Clock.fixed(NOW, ZoneOffset.UTC));
  }

  @AfterEach
  void tearDown() throws Exception {
    server.shutdown();
  }

  private static Reason reasonOf(Runnable call) {
    try {
      call.run();
    } catch (PostmortemIssueException e) {
      return e.reason();
    }
    return null;
  }

  private String save(String description, String repo) {
    RcaResponse result =
        new RcaResponse(
            "HikariPool exhausted",
            "HIGH",
            List.of("ERROR HikariPool-1 - Connection is not available"),
            List.of(),
            List.of(),
            List.of("Set a query timeout"),
            NOW);
    RcaRequest request = new RcaRequest(description, null, "logs", repo, "main", null);
    return history.save(request, result, "api").analysisId();
  }

  @Test
  void opensIssueWithPostmortemAndRemembersIt() throws Exception {
    String id = save("Checkout times out\nat peak", "https://github.com/acme/shop.git");
    server.enqueue(new MockResponse().setResponseCode(201).setBody(CREATED));

    var outcome = service.open(id, null, "caller-token").orElseThrow();

    assertThat(outcome.created()).isTrue();
    assertThat(outcome.issue())
        .isEqualTo(
            new PostmortemIssue("acme/shop", 12, "https://github.com/acme/shop/issues/12", NOW));
    RecordedRequest sent = server.takeRequest();
    assertThat(sent.getMethod()).isEqualTo("POST");
    assertThat(sent.getPath()).isEqualTo("/repos/acme/shop/issues");
    assertThat(sent.getHeader("Authorization")).isEqualTo("Bearer caller-token");
    JsonNode body = mapper.readTree(sent.getBody().readUtf8());
    assertThat(body.path("title").asText()).isEqualTo("Postmortem: Checkout times out at peak");
    assertThat(body.path("body").asText())
        .contains("HikariPool exhausted")
        .contains("Set a query timeout");
    assertThat(history.find(id).orElseThrow().postmortemIssues()).containsExactly(outcome.issue());

    var again = service.open(id, "ACME/shop", "caller-token").orElseThrow();
    assertThat(again.created()).isFalse();
    assertThat(again.issue().number()).isEqualTo(12);
    assertThat(server.getRequestCount()).isEqualTo(1);
  }

  @Test
  void eachRepositoryKeepsItsOwnIssue() throws Exception {
    String id = save("NPE on login", "https://github.com/acme/shop");
    server.enqueue(new MockResponse().setResponseCode(201).setBody(CREATED));
    String other = "{\"number\":3,\"html_url\":\"https://github.com/acme/ops/issues/3\"}";
    server.enqueue(new MockResponse().setResponseCode(201).setBody(other));

    service.open(id, null, "t");
    service.open(id, "acme/ops", "t");
    var backToShop = service.open(id, "acme/shop", "t").orElseThrow();
    var backToOps = service.open(id, "acme/ops", "t").orElseThrow();

    assertThat(backToShop.created()).isFalse();
    assertThat(backToShop.issue().number()).isEqualTo(12);
    assertThat(backToOps.created()).isFalse();
    assertThat(backToOps.issue().number()).isEqualTo(3);
    assertThat(server.getRequestCount()).isEqualTo(2);
    assertThat(history.find(id).orElseThrow().postmortemIssues()).hasSize(2);
  }

  @Test
  void serviceToken_onlyOpensIssuesInTheAnalysisRepository() throws Exception {
    properties.getGit().setGithubToken("service-token");
    String id = save("NPE on login", "git@github.com:acme/shop.git");

    Reason reason = reasonOf(() -> service.open(id, "evil/elsewhere", null));
    assertThat(reason).isEqualTo(Reason.REPOSITORY_NOT_ALLOWED);
    assertThat(server.getRequestCount()).isZero();

    server.enqueue(new MockResponse().setResponseCode(201).setBody(CREATED));
    var outcome = service.open(id, "https://github.com/acme/shop", " ").orElseThrow();
    assertThat(outcome.issue().repo()).isEqualTo("acme/shop");
    assertThat(server.takeRequest().getHeader("Authorization")).isEqualTo("Bearer service-token");
  }

  @Test
  void configuredRepo_isUsedWhenTheAnalysisHasNone() throws Exception {
    properties.getGit().setRepoUrl("https://github.com/acme/api");
    String id = save("Disk full", "/srv/checkouts/api");
    server.enqueue(new MockResponse().setResponseCode(201).setBody(CREATED));

    var outcome = service.open(id, null, "t").orElseThrow();

    assertThat(outcome.issue().repo()).isEqualTo("acme/api");
    assertThat(server.takeRequest().getPath()).isEqualTo("/repos/acme/api/issues");
  }

  @Test
  void missingTokenOrRepository_isRefusedBeforeCallingGitHub() {
    String id = save("Disk full", "/srv/checkouts/api");

    assertThat(reasonOf(() -> service.open(id, null, null))).isEqualTo(Reason.NO_TOKEN);
    assertThat(reasonOf(() -> service.open(id, null, "t"))).isEqualTo(Reason.NO_REPOSITORY);
    assertThat(reasonOf(() -> service.open(id, "../etc", "t"))).isEqualTo(Reason.NO_REPOSITORY);
    assertThat(server.getRequestCount()).isZero();
    assertThat(service.open("missing", null, "t")).isEmpty();
  }

  @Test
  void gitHubRefusal_isReportedAndNothingIsRemembered() {
    String id = save("NPE on login", "https://github.com/acme/shop");
    server.enqueue(new MockResponse().setResponseCode(410).setBody("{}"));

    assertThatThrownBy(() -> service.open(id, null, "t"))
        .isInstanceOfSatisfying(
            PostmortemIssueException.class,
            e -> {
              assertThat(e.reason()).isEqualTo(Reason.GITHUB_ERROR);
              assertThat(e.getMessage()).contains("Issues are turned off in acme/shop");
            });
    assertThat(history.find(id).orElseThrow().postmortemIssues()).isEmpty();
  }

  @Test
  void issueIsKeptAcrossRestarts(@TempDir Path dir) throws Exception {
    properties.getHistory().setDir(dir.toString());
    history = new AnalysisHistoryService(properties.getHistory(), Clock.fixed(NOW, ZoneOffset.UTC));
    service =
        new PostmortemIssueService(
            history, properties, HttpClient.newHttpClient(), Clock.fixed(NOW, ZoneOffset.UTC));
    String id = save("NPE on login", "https://github.com/acme/shop");
    server.enqueue(new MockResponse().setResponseCode(201).setBody(CREATED));
    service.open(id, null, "t");

    AnalysisHistoryService reloaded =
        new AnalysisHistoryService(properties.getHistory(), Clock.systemUTC());

    assertThat(reloaded.find(id).orElseThrow().postmortemIssueIn("acme/shop").orElseThrow().url())
        .isEqualTo("https://github.com/acme/shop/issues/12");
  }

  @Test
  void parseRepo_acceptsCommonFormsOnly() {
    assertThat(PostmortemIssueService.parseRepo("acme/shop", false)).isEqualTo("acme/shop");
    assertThat(PostmortemIssueService.parseRepo("https://github.com/acme/shop.git/", false))
        .isEqualTo("acme/shop");
    assertThat(PostmortemIssueService.parseRepo("https://***@github.com/acme/shop", false))
        .isEqualTo("acme/shop");
    assertThat(PostmortemIssueService.parseRepo("git@github.com:acme/shop.git", false))
        .isEqualTo("acme/shop");
    assertThat(PostmortemIssueService.parseRepo("https://gitlab.com/acme/shop", false)).isNull();
    assertThat(PostmortemIssueService.parseRepo("https://ghe.acme.io/acme/shop", true))
        .isEqualTo("acme/shop");
    assertThat(PostmortemIssueService.parseRepo("acme/shop/issues", false)).isNull();
    assertThat(PostmortemIssueService.parseRepo("../shop", false)).isNull();
    assertThat(PostmortemIssueService.parseRepo("acme/shop?x=1", false)).isNull();
    assertThat(PostmortemIssueService.parseRepo(" ", false)).isNull();
  }

  @Test
  void titleAndBody_areKeptWithinGitHubLimits() {
    AnalysisRecord longOne =
        new AnalysisRecord("abc", "api", NOW, "x".repeat(500), null, null, null);
    assertThat(PostmortemIssueService.title(longOne))
        .hasSize("Postmortem: ".length() + PostmortemIssueService.MAX_TITLE_CHARS + 1)
        .endsWith("…");
    AnalysisRecord blank = new AnalysisRecord("abc-123", "api", NOW, " ", null, null, null);
    assertThat(PostmortemIssueService.title(blank)).isEqualTo("Postmortem: analysis rca-abc-123");

    String big = "y".repeat(PostmortemIssueService.MAX_BODY_CHARS + 10);
    assertThat(PostmortemIssueService.body(big))
        .startsWith("y".repeat(PostmortemIssueService.MAX_BODY_CHARS))
        .contains("cut to fit a GitHub issue")
        .hasSizeLessThan(65_536);
    assertThat(PostmortemIssueService.body("short")).isEqualTo("short");
  }
}
