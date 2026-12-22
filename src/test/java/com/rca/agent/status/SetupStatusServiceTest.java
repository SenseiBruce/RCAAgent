package com.rca.agent.status;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.rca.agent.alert.AlertService;
import com.rca.agent.config.RcaProperties;
import com.rca.agent.history.AnalysisHistoryService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SetupStatusServiceTest {

  @TempDir Path temp;

  private RcaProperties properties;
  private AlertService alerts;

  @BeforeEach
  void setUp() {
    properties = new RcaProperties();
    properties.getLlm().setProvider("openrouter");
    properties.getLlm().getOpenrouter().setApiKey("or-key-123");
    properties.getLlm().getOpenrouter().setModel("anthropic/claude-3.5-sonnet");
    properties.getHistory().setDir(temp.resolve("history").toString());
    alerts = mock(AlertService.class);
    when(alerts.queueStatus()).thenReturn(new AlertService.QueueStatus(0, 0, 20, 2));
  }

  private SetupStatus status() {
    AnalysisHistoryService history =
        new AnalysisHistoryService(properties.getHistory(), Clock.systemUTC());
    return new SetupStatusService(properties, history, alerts).status();
  }

  @Test
  void workingSetup_isReady() {
    SetupStatus status = status();

    assertThat(status.ready()).isTrue();
    assertThat(status.problems()).isEmpty();
    assertThat(status.warnings()).isEmpty();
    assertThat(status.llm())
        .isEqualTo(new SetupStatus.Llm("openrouter", "anthropic/claude-3.5-sonnet", true));
    assertThat(status.history()).isEqualTo(new SetupStatus.History(true, "disk", true, 0, 500));
    assertThat(status.alerts().queueCapacity()).isEqualTo(20);
    assertThat(status.alerts().workers()).isEqualTo(2);
    assertThat(status.evalEnabled()).isFalse();
  }

  @Test
  void missingApiKey_isAProblem() {
    properties.getLlm().getOpenrouter().setApiKey("  ");

    SetupStatus status = status();

    assertThat(status.ready()).isFalse();
    assertThat(status.llm().keySet()).isFalse();
    assertThat(status.problems())
        .containsExactly("OPENROUTER_API_KEY is not set, so every analysis fails.");
  }

  @Test
  void openAiWithoutAKey_isAProblem() {
    properties.getLlm().setProvider("OpenAI");
    properties.getLlm().getOpenai().setModel("gpt-4o");

    SetupStatus status = status();

    assertThat(status.ready()).isFalse();
    assertThat(status.llm()).isEqualTo(new SetupStatus.Llm("openai", "gpt-4o", false));
    assertThat(status.problems()).anyMatch(p -> p.startsWith("OPENAI_API_KEY is not set"));
  }

  @Test
  void bedrockAndFake_needNoKey() {
    properties.getLlm().setProvider("bedrock");
    properties.getLlm().getBedrock().setModelId("anthropic.claude-3-sonnet");
    SetupStatus bedrock = status();
    assertThat(bedrock.ready()).isTrue();
    assertThat(bedrock.llm())
        .isEqualTo(new SetupStatus.Llm("bedrock", "anthropic.claude-3-sonnet", null));

    properties.getLlm().setProvider("fake");
    SetupStatus fake = status();
    assertThat(fake.ready()).isTrue();
    assertThat(fake.llm()).isEqualTo(new SetupStatus.Llm("fake", null, null));
    assertThat(fake.warnings()).anyMatch(w -> w.startsWith("LLM_PROVIDER is fake"));
  }

  @Test
  void historyInMemoryOrOff() {
    properties.getHistory().setDir("");
    SetupStatus memory = status();
    assertThat(memory.ready()).isTrue();
    assertThat(memory.history().storage()).isEqualTo("memory");
    assertThat(memory.history().writable()).isNull();
    assertThat(memory.warnings()).anyMatch(w -> w.startsWith("RCA_HISTORY_DIR is not set"));

    properties.getHistory().setEnabled(false);
    SetupStatus off = status();
    assertThat(off.history()).isEqualTo(new SetupStatus.History(false, "off", null, 0, 500));
    assertThat(off.warnings()).isEmpty();
  }

  @Test
  void historyDirThatCantBeWritten_isAProblem() throws Exception {
    Path file = Files.writeString(temp.resolve("not-a-dir"), "x");
    properties.getHistory().setDir(file.resolve("history").toString());

    SetupStatus status = status();

    assertThat(status.ready()).isFalse();
    assertThat(status.history().writable()).isFalse();
    assertThat(status.problems()).anyMatch(p -> p.startsWith("RCA_HISTORY_DIR can't be written"));
  }

  @Test
  void writable_looksAtTheClosestFolderThatExists() {
    assertThat(SetupStatusService.writable(temp.resolve("a/b/c").toString())).isTrue();
    assertThat(SetupStatusService.writable(temp.toString())).isTrue();
  }

  @Test
  void webhooksAndNotifications_areListedByName_withoutTheirValues() {
    properties.getAlerts().getGithub().setSecret("gh-secret-value");
    properties.getAlerts().getOpsgenie().setToken("og-token-value");
    properties.getAlerts().getJenkins().setToken("jenkins-token-value");
    properties.getAlerts().getSlack().setWebhookUrl("https://hooks.slack.com/services/T0/B0/xyz");
    properties.getGit().setRepoUrl("https://github.com/acme/shop");

    SetupStatus status = status();

    assertThat(status.alerts().webhooks())
        .containsEntry("github", true)
        .containsEntry("opsgenie", true)
        .containsEntry("sentry", false)
        .containsEntry("alertmanager", false)
        .containsEntry("pagerduty", false)
        .containsEntry("generic", false)
        .containsEntry("jenkins", true)
        .containsEntry("gitlab", false)
        .containsEntry("circleci", false)
        .doesNotContainKey("slack");
    assertThat(status.notifications())
        .containsEntry("slack", true)
        .containsEntry("teams", false)
        .doesNotContainKey("github")
        .doesNotContainKey("jenkins");
    assertThat(status.git()).isEqualTo(new SetupStatus.Git(true, false));
    assertThat(status.toString())
        .doesNotContain("gh-secret-value")
        .doesNotContain("og-token-value")
        .doesNotContain("jenkins-token-value")
        .doesNotContain("hooks.slack.com")
        .doesNotContain("or-key-123")
        .doesNotContain("acme/shop")
        .doesNotContain(temp.toString());
  }

  @Test
  void fullAlertQueue_isAWarning() {
    when(alerts.queueStatus()).thenReturn(new AlertService.QueueStatus(20, 2, 20, 2));

    SetupStatus status = status();

    assertThat(status.ready()).isTrue();
    assertThat(status.alerts().queued()).isEqualTo(20);
    assertThat(status.alerts().running()).isEqualTo(2);
    assertThat(status.warnings()).anyMatch(w -> w.startsWith("The alert queue is full"));
  }
}
