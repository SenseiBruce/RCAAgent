package com.rca.agent.alert;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rca.agent.config.RcaProperties;
import com.rca.agent.history.AnalysisHistoryService;
import com.rca.agent.history.FeedbackVerdict;
import com.rca.agent.history.IncidentTrends;
import com.rca.agent.history.IncidentTrends.DayCount;
import com.rca.agent.history.IncidentTrends.HotFile;
import com.rca.agent.history.IncidentTrends.RecurringIncident;
import com.rca.agent.model.RcaRequest;
import com.rca.agent.model.RcaResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TeamsNotifierTest {

  private MockWebServer server;
  private RcaProperties properties;

  private final AlertEvent event =
      new AlertEvent(
          "sentry",
          "Sentry alert: see [the fix](https://evil.example.com)",
          null,
          null,
          null,
          null,
          "https://acme.sentry.io/issues/42/",
          null);

  @BeforeEach
  void setUp() throws Exception {
    server = new MockWebServer();
    server.start();
    properties = new RcaProperties();
  }

  @AfterEach
  void tearDown() throws Exception {
    server.shutdown();
  }

  private TestableTeams teams(AnalysisHistoryService history) {
    return new TestableTeams(properties, server.url("/hook").toString(), history);
  }

  private static RcaResponse response(String rootCause) {
    return new RcaResponse(
        rootCause,
        "HIGH",
        List.of(),
        List.of(),
        List.of(),
        List.of("Raise the pool size", "Add an alert"),
        Instant.parse("2026-12-13T10:00:00Z"));
  }

  /** The Adaptive Card in the posted message, after checking the message around it. */
  private JsonNode postedCard() throws Exception {
    RecordedRequest request = server.takeRequest();
    assertThat(request.getHeader("Content-Type")).contains("application/json");
    JsonNode message = new ObjectMapper().readTree(request.getBody().readUtf8());
    assertThat(message.path("type").asText()).isEqualTo("message");
    JsonNode attachment = message.path("attachments").path(0);
    assertThat(attachment.path("contentType").asText())
        .isEqualTo("application/vnd.microsoft.card.adaptive");
    JsonNode card = attachment.path("content");
    assertThat(card.path("type").asText()).isEqualTo("AdaptiveCard");
    return card;
  }

  private static List<String> texts(JsonNode card) {
    List<String> texts = new ArrayList<>();
    for (JsonNode block : card.path("body")) {
      texts.add(block.path("text").asText());
    }
    return texts;
  }

  private static List<String> actions(JsonNode card) {
    List<String> actions = new ArrayList<>();
    for (JsonNode action : card.path("actions")) {
      actions.add(action.path("title").asText() + " " + action.path("url").asText());
    }
    return actions;
  }

  @Test
  void disabled_withoutUrlOrWithNonHttpsUrl() {
    TeamsNotifier teams = new TeamsNotifier(properties, null);
    assertThat(teams.isEnabled()).isFalse();
    assertThat(teams.notifyResult(event, response("x"))).isFalse();
    properties.getAlerts().getTeams().setWebhookUrl(server.url("/hook").toString());
    assertThat(teams.isEnabled()).isFalse();
    assertThat(teams.notifyFailure(event, "x")).isFalse();
    assertThat(server.getRequestCount()).isZero();
    properties.getAlerts().getTeams().setWebhookUrl("https://example.webhook.office.com/x");
    assertThat(teams.isEnabled()).isTrue();
  }

  @Test
  void notifyResult_postsAnAdaptiveCard() throws Exception {
    server.enqueue(new MockResponse().setResponseCode(202));

    assertThat(teams(null).notifyResult(event, response("Pool too small").withAnalysisId("id-1")))
        .isTrue();

    JsonNode card = postedCard();
    assertThat(texts(card))
        .containsExactly(
            "Root cause analysis for sentry",
            "Sentry alert: see [the fix] (https://evil.example.com)",
            "",
            "Root cause",
            "Pool too small",
            "First step",
            "Raise the pool size");
    JsonNode facts = card.path("body").path(2).path("facts");
    assertThat(facts.path(0).path("title").asText()).isEqualTo("Severity");
    assertThat(facts.path(0).path("value").asText()).isEqualTo("HIGH");
    assertThat(facts.path(1).path("value").asText()).isEqualTo("id-1");
    assertThat(actions(card)).containsExactly("Open the alert https://acme.sentry.io/issues/42/");
  }

  @Test
  void notifyResult_namesPastIncidentsAndLinksThePostmortem() throws Exception {
    AnalysisHistoryService history =
        new AnalysisHistoryService(
            new RcaProperties.HistoryProperties(),
            Clock.fixed(Instant.parse("2026-12-10T08:00:00Z"), ZoneOffset.UTC));
    RcaResponse past =
        history.save(
            new RcaRequest("Checkout pool exhausted again", null, null, null, null, null),
            response("HikariCP connection pool exhausted by slow checkout queries"),
            "api");
    history.recordFeedback(past.analysisId(), FeedbackVerdict.CORRECT, null);
    history.save(
        new RcaRequest("Disk full on workers", null, null, null, null, null),
        response("Log rotation stopped"),
        "api");
    RcaResponse now =
        history.save(
            new RcaRequest("Checkout connection pool exhausted", null, null, null, null, null),
            response("HikariCP connection pool exhausted by slow checkout queries"),
            "alertmanager");
    properties.getAlerts().getSlack().setPublicUrl("https://rca.example.com/");
    server.enqueue(new MockResponse().setResponseCode(200));

    teams(history).notifyResult(event, now);

    JsonNode card = postedCard();
    assertThat(texts(card))
        .contains("Seen before")
        .contains(
            "- Checkout pool exhausted again — root cause: HikariCP connection pool exhausted by"
                + " slow checkout queries (2026-12-10, reviewed: correct, "
                + past.analysisId()
                + ")")
        .noneMatch(t -> t.contains("Disk full"));
    assertThat(actions(card))
        .containsExactly(
            "Open the alert https://acme.sentry.io/issues/42/",
            "Postmortem draft https://rca.example.com/api/v1/rca/analyses/"
                + now.analysisId()
                + "/postmortem");
  }

  @Test
  void notifyResult_survivesHistoryErrors_andSkipsNonHttpsLinks() throws Exception {
    AnalysisHistoryService history = mock(AnalysisHistoryService.class);
    when(history.similarTo(any(), anyInt())).thenThrow(new IllegalStateException("disk"));
    properties.getAlerts().getSlack().setPublicUrl("http://rca.example.com");
    AlertEvent plain =
        new AlertEvent("generic", "Checkout slow", null, null, null, null, null, null);
    server.enqueue(new MockResponse().setResponseCode(200));

    assertThat(teams(history).notifyResult(plain, response("x").withAnalysisId("id-1"))).isTrue();

    JsonNode card = postedCard();
    assertThat(texts(card)).contains("x").doesNotContain("Seen before");
    assertThat(card.has("actions")).isFalse();
  }

  @Test
  void notifyFailure_postsTheReason_andReportsHttpErrors() throws Exception {
    server.enqueue(new MockResponse().setResponseCode(500));

    assertThat(teams(null).notifyFailure(event, "LLM down")).isFalse();

    JsonNode card = postedCard();
    assertThat(texts(card))
        .containsExactly(
            "Root cause analysis failed for sentry",
            "Sentry alert: see [the fix] (https://evil.example.com)",
            "Reason",
            "LLM down");
    assertThat(actions(card)).containsExactly("Open the alert https://acme.sentry.io/issues/42/");
  }

  @Test
  void unreachableServer_returnsFalse() throws Exception {
    TestableTeams teams = teams(null);
    server.shutdown();
    assertThat(teams.notifyFailure(event, "x")).isFalse();
  }

  @Test
  void plain_keepsTextButBreaksMarkdownLinks() {
    assertThat(TeamsNotifier.plain(null)).isEmpty();
    assertThat(TeamsNotifier.plain("a [b](c) *d*")).isEqualTo("a [b] (c) *d*");
  }

  /** Lets tests post to the plain-http mock server. */
  private static IncidentTrends digestWeek(int total, List<RecurringIncident> recurring) {
    List<DayCount> days = new ArrayList<>();
    for (int d = 11; d <= 17; d++) days.add(new DayCount("2026-12-" + d, 0, Map.of()));
    Map<String, Integer> bySeverity = new LinkedHashMap<>();
    if (total > 0) {
      bySeverity.put("CRITICAL", 1);
      bySeverity.put("HIGH", total - 1);
    }
    return new IncidentTrends(
        Instant.parse("2026-12-11T00:00:00Z"),
        Instant.parse("2026-12-18T00:00:00Z"),
        "UTC",
        7,
        total,
        bySeverity,
        total == 0 ? Map.of() : Map.of("sentry", total),
        days,
        total == 0
            ? List.of()
            : List.of(new HotFile("src/Pool.java", 3, Instant.EPOCH, List.of("a", "b"))),
        recurring);
  }

  @Test
  void notifyDigest_postsCountsRecurringIncidentsAndFiles() throws Exception {
    server.enqueue(new MockResponse().setResponseCode(202));
    Instant last = Instant.parse("2026-12-16T09:00:00Z");
    RecurringIncident pool =
        new RecurringIncident(
            "Pool timeout, see [this](https://evil.example.com)",
            "HIGH",
            3,
            last,
            last,
            List.of("id 1", "older"));

    assertThat(teams(null).notifyDigest(digestWeek(4, List.of(pool)), "https://rca.example.com/"))
        .isTrue();

    JsonNode card = postedCard();
    assertThat(texts(card))
        .containsExactly(
            "Incident digest, Dec 11 to Dec 17 (UTC)",
            "",
            "Keeps coming back",
            "- Pool timeout, see [this] (https://evil.example.com) — 3 times, last Dec 16"
                + " ([latest postmortem draft]"
                + "(https://rca.example.com/api/v1/rca/analyses/id+1/postmortem))",
            "Files that keep coming up",
            "- src/Pool.java — 3 incidents");
    JsonNode facts = card.path("body").path(1).path("facts");
    assertThat(facts.path(0).path("value").asText()).isEqualTo("4");
    assertThat(facts.path(1).path("value").asText()).isEqualTo("1 CRITICAL, 3 HIGH");
    assertThat(facts.path(2).path("value").asText()).isEqualTo("4 sentry");
    assertThat(actions(card)).containsExactly("Open RCA Agent https://rca.example.com/");
  }

  @Test
  void notifyDigest_quietWeekWithoutPublicUrl() throws Exception {
    server.enqueue(new MockResponse().setResponseCode(202));

    assertThat(teams(null).notifyDigest(digestWeek(0, List.of()), null)).isTrue();

    JsonNode card = postedCard();
    assertThat(texts(card))
        .containsExactly("Incident digest, Dec 11 to Dec 17 (UTC)", "No incidents were analyzed.");
    assertThat(card.has("actions")).isFalse();
  }

  @Test
  void digestCard_withoutPublicUrl_namesTheAnalysisInstead() {
    Instant last = Instant.parse("2026-12-16T09:00:00Z");
    RecurringIncident pool =
        new RecurringIncident("Pool timeout", "HIGH", 2, last, last, List.of("id-1"));

    JsonNode card = teams(null).digestCard(digestWeek(2, List.of(pool)), "http://plain.example");

    assertThat(texts(card)).contains("- Pool timeout — 2 times, last Dec 16 (id-1)");
    assertThat(card.has("actions")).isFalse();
  }

  @Test
  void notifyDigest_whenOff_postsNothing() {
    TeamsNotifier teams = new TeamsNotifier(properties, null);

    assertThat(teams.notifyDigest(digestWeek(0, List.of()), null)).isFalse();
    assertThat(server.getRequestCount()).isZero();
  }

  private static final class TestableTeams extends TeamsNotifier {
    TestableTeams(RcaProperties properties, String url, AnalysisHistoryService history) {
      super(properties, history);
      properties.getAlerts().getTeams().setWebhookUrl(url);
    }

    @Override
    public boolean isEnabled() {
      return true;
    }
  }
}
