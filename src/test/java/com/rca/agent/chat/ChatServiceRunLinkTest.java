package com.rca.agent.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.rca.agent.alert.AlertEvent;
import com.rca.agent.alert.GitHubRunAnalyzer;
import com.rca.agent.alert.GitHubRunException;
import com.rca.agent.config.RcaProperties;
import com.rca.agent.fix.AutoFixService;
import com.rca.agent.llm.LlmProvider;
import com.rca.agent.model.RcaResponse;
import com.rca.agent.service.RcaException;
import com.rca.agent.service.RcaService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ChatServiceRunLinkTest {

  private static final String LINK = "https://github.com/acme/shop/actions/runs/77";
  private static final String MESSAGE = "CI is red again: " + LINK + " can you look?";

  private LlmProvider llm;
  private GitHubRunAnalyzer analyzer;
  private ChatService chat;

  @BeforeEach
  void setUp() {
    llm = mock(LlmProvider.class);
    analyzer = mock(GitHubRunAnalyzer.class);
    chat =
        new ChatService(
            llm, mock(RcaService.class), mock(AutoFixService.class), new RcaProperties(), analyzer);
    when(analyzer.findRunLink(anyString())).thenReturn(Optional.empty());
    when(analyzer.findRunLink(MESSAGE)).thenReturn(Optional.of(LINK));
  }

  @Test
  void runLink_isAnalyzedWithoutAskingTheModel() {
    RcaResponse rca =
        new RcaResponse(
            "Flaky Redis container",
            "MEDIUM",
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            Instant.now());
    AlertEvent event =
        new AlertEvent(
            "github-actions",
            "GitHub Actions workflow 'CI' failure in acme/shop on branch main (run #12)",
            null,
            "https://github.com/acme/shop.git",
            "main",
            null,
            LINK,
            new AlertEvent.WorkflowRun("acme/shop", 77));
    when(analyzer.analyzeRun(LINK)).thenReturn(new GitHubRunAnalyzer.RunAnalysis(event, rca));

    ChatResponse response = chat.chat(new ChatRequest(MESSAGE, "s1"));

    assertThat(response.action()).isEqualTo("rca_complete");
    assertThat(response.rca().rootCause()).isEqualTo("Flaky Redis container");
    assertThat(response.message())
        .startsWith("I read that run from GitHub: GitHub Actions workflow 'CI' failure")
        .contains("Flaky Redis container");
    verify(llm, never()).analyze(anyString());

    // The repository goes into the conversation, so a later fix request knows where to push.
    when(llm.analyze(anyString())).thenReturn("Sure.");
    chat.chat(new ChatRequest("thanks", "s1"));
    verify(llm)
        .analyze(
            org.mockito.ArgumentMatchers.argThat(
                prompt ->
                    prompt.contains("Repository: https://github.com/acme/shop.git, branch main")));

    ChatResponse details = chat.chat(new ChatRequest("📝 More details", "s1"));
    assertThat(details.action()).isEqualTo("rca_details");
  }

  @Test
  void fixAfterRunLink_targetsTheRunsRepositoryAndBranch() throws Exception {
    AutoFixService autoFix = mock(AutoFixService.class);
    RcaProperties props = new RcaProperties();
    props.getGit().setGithubToken("ghp_server");
    props.getGit().setRepoUrl("https://github.com/acme/other.git");
    props.getGit().setDefaultBranch("main");
    chat = new ChatService(llm, mock(RcaService.class), autoFix, props, analyzer);
    RcaResponse rca =
        new RcaResponse("cause", "HIGH", List.of(), List.of(), List.of(), List.of(), Instant.now());
    AlertEvent event =
        new AlertEvent(
            "github-actions",
            "GitHub Actions workflow 'CI' failure in acme/shop on branch release",
            null,
            "https://github.com/acme/shop.git",
            "release",
            null,
            LINK,
            new AlertEvent.WorkflowRun("acme/shop", 77));
    when(analyzer.analyzeRun(LINK)).thenReturn(new GitHubRunAnalyzer.RunAnalysis(event, rca));
    chat.chat(new ChatRequest(MESSAGE, "s1"));

    when(llm.analyze(anyString()))
        .thenReturn(
            "{\"action\":\"fix\",\"params\":{\"rootCause\":\"cause\",\"issueDescription\":\"CI\"}}");
    when(autoFix.fix(org.mockito.ArgumentMatchers.any(), anyString()))
        .thenReturn(mock(com.rca.agent.fix.FixResponse.class));
    chat.chat(new ChatRequest("✅ Yes, create a fix PR", "s1"));

    org.mockito.ArgumentCaptor<com.rca.agent.fix.FixRequest> request =
        org.mockito.ArgumentCaptor.forClass(com.rca.agent.fix.FixRequest.class);
    verify(autoFix).fix(request.capture(), org.mockito.ArgumentMatchers.eq("ghp_server"));
    assertThat(request.getValue().repoUrl()).isEqualTo("https://github.com/acme/shop.git");
    assertThat(request.getValue().branch()).isEqualTo("release");
  }

  @Test
  void runThatCannotBeAnalyzed_explainsWhy() {
    when(analyzer.analyzeRun(LINK))
        .thenThrow(
            new GitHubRunException(
                GitHubRunException.Reason.DID_NOT_FAIL, "Run 77 finished with 'success'."));

    ChatResponse response = chat.chat(new ChatRequest(MESSAGE, "s2"));

    assertThat(response.action()).isEqualTo("rca_failed");
    assertThat(response.message()).contains("couldn't analyze that run").contains("'success'");
    assertThat(response.rca()).isNull();
  }

  @Test
  void analysisFailure_isReported() {
    when(analyzer.analyzeRun(LINK)).thenThrow(new RcaException("model unavailable"));

    ChatResponse response = chat.chat(new ChatRequest(MESSAGE, "s3"));

    assertThat(response.action()).isEqualTo("rca_failed");
    assertThat(response.message()).contains("Analysis failed").contains("model unavailable");
  }

  @Test
  void messageWithoutRunLink_goesToTheModel() {
    when(llm.analyze(anyString())).thenReturn("What are you seeing?");

    ChatResponse response = chat.chat(new ChatRequest("the build broke", "s4"));

    assertThat(response.message()).isEqualTo("What are you seeing?");
    verify(analyzer, never()).analyzeRun(anyString());
  }
}
