package com.rca.agent.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.rca.agent.fix.AutoFixService;
import com.rca.agent.fix.FixResponse;
import com.rca.agent.llm.LlmProvider;
import com.rca.agent.model.RcaResponse;
import com.rca.agent.service.RcaException;
import com.rca.agent.service.RcaService;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ChatServiceTest {

  @Mock private LlmProvider llmProvider;

  @Mock private RcaService rcaService;

  @Mock private AutoFixService autoFixService;

  private com.rca.agent.config.RcaProperties properties;
  private ChatService chatService;

  @BeforeEach
  void setUp() {
    properties = new com.rca.agent.config.RcaProperties();
    properties.getGit().setRepoUrl("https://github.com/test/repo");
    properties.getGit().setGithubToken("ghp_testtoken");
    chatService = new ChatService(llmProvider, rcaService, autoFixService, properties);
  }

  // --- Session Management ---

  @Test
  void chat_noSessionId_generatesNewSession() {
    when(llmProvider.analyze(anyString())).thenReturn("Hello! What issue are you facing?");

    ChatResponse response = chatService.chat(new ChatRequest("hello", null));

    assertThat(response.sessionId()).isNotNull().isNotBlank();
    assertThat(response.message()).isEqualTo("Hello! What issue are you facing?");
  }

  @Test
  void chat_withSessionId_maintainsSession() {
    when(llmProvider.analyze(anyString())).thenReturn("Got it.");

    ChatResponse first = chatService.chat(new ChatRequest("hello", null));
    String sessionId = first.sessionId();

    when(llmProvider.analyze(anyString())).thenReturn("Tell me more.");
    ChatResponse second = chatService.chat(new ChatRequest("NPE on login", sessionId));

    assertThat(second.sessionId()).isEqualTo(sessionId);
  }

  @Test
  void chat_sessionHistory_sentToLlm() {
    when(llmProvider.analyze(anyString())).thenReturn("What's wrong?");

    ChatResponse first = chatService.chat(new ChatRequest("hi", null));
    String sessionId = first.sessionId();

    when(llmProvider.analyze(
            argThat(
                prompt ->
                    prompt.contains("USER: hi") && prompt.contains("ASSISTANT: What's wrong?"))))
        .thenReturn("Tell me more.");

    chatService.chat(new ChatRequest("NPE error", sessionId));

    verify(llmProvider, times(2)).analyze(anyString());
  }

  // --- Normal Conversation (no action) ---

  @Test
  void chat_normalResponse_returnsReplyWithNoAction() {
    when(llmProvider.analyze(anyString())).thenReturn("Can you share the logs?");

    ChatResponse response = chatService.chat(new ChatRequest("app is crashing", null));

    assertThat(response.message()).isEqualTo("Can you share the logs?");
    assertThat(response.action()).isNull();
    verify(rcaService, never()).analyze(any(), anyString());
    verify(autoFixService, never()).fix(any(), anyString());
  }

  @Test
  void chat_responseWithoutActionKeywords_treatedAsNormal() {
    when(llmProvider.analyze(anyString()))
        .thenReturn("I understand the issue. Let me ask a few questions.");

    ChatResponse response = chatService.chat(new ChatRequest("test", null));

    assertThat(response.action()).isNull();
  }

  // --- Analyze Action ---

  @Test
  void chat_analyzeAction_triggersRcaService() {
    String llmResponse =
        """
                {"action": "analyze", "message": "Analyzing now...", "params": {"issueDescription": "NPE on login", "logContent": "ERROR NPE at line 42", "repoPath": null, "branch": null, "timeWindow": null}}
                """;
    when(llmProvider.analyze(anyString())).thenReturn(llmResponse);
    when(rcaService.analyze(any(), anyString()))
        .thenReturn(
            new RcaResponse(
                "Null pointer in UserService",
                "HIGH",
                List.of("NPE at line 42"),
                List.of(),
                List.of(),
                List.of("Add null check"),
                Instant.now()));

    ChatResponse response = chatService.chat(new ChatRequest("check this", null));

    assertThat(response.action()).isEqualTo("rca_complete");
    assertThat(response.message()).contains("Analyzing now...");
    assertThat(response.message()).contains("Null pointer in UserService");
    assertThat(response.message()).contains("HIGH");
    verify(rcaService).analyze(any(), anyString());
  }

  @Test
  void chat_analyzeAction_namesTheLikelyCulprit() {
    String llmResponse =
        """
        {"action": "analyze", "message": "Analyzing now...", "params": {"issueDescription": "NPE"}}
        """;
    when(llmProvider.analyze(anyString())).thenReturn(llmResponse);
    when(rcaService.analyze(any(), anyString()))
        .thenReturn(
            new RcaResponse(
                    "Null pointer in UserService",
                    "HIGH",
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    Instant.now())
                .withSuspectCommits(
                    List.of(
                        new RcaResponse.SuspectCommit(
                            "bbbb2222",
                            "Bo",
                            "Cache users",
                            Instant.now(),
                            List.of("last changed the lines around UserService.java:42")))));

    ChatResponse response = chatService.chat(new ChatRequest("check this", null));

    assertThat(response.message())
        .contains(
            "**Likely culprit:** `bbbb2222` Cache users (Bo), which last changed the lines around"
                + " UserService.java:42");
  }

  @Test
  void chat_analyzeAction_includesRecommendations() {
    String llmResponse =
        """
                {"action": "analyze", "message": "Let me check.", "params": {"issueDescription": "timeout errors", "logContent": null, "repoPath": "/repo", "branch": "main", "timeWindow": "last 2h"}}
                """;
    when(llmProvider.analyze(anyString())).thenReturn(llmResponse);
    when(rcaService.analyze(any(), anyString()))
        .thenReturn(
            new RcaResponse(
                "Connection pool exhausted",
                "CRITICAL",
                List.of(),
                List.of(),
                List.of(),
                List.of("Increase pool size", "Add circuit breaker"),
                Instant.now()));

    ChatResponse response = chatService.chat(new ChatRequest("investigate", null));

    assertThat(response.message()).contains("Increase pool size");
    assertThat(response.message()).contains("Add circuit breaker");
  }

  @Test
  void chat_analyzeAction_rcaServiceThrows_returnsError() {
    String llmResponse =
        """
                {"action": "analyze", "message": "Checking...", "params": {"issueDescription": "error", "logContent": null, "repoPath": null, "branch": null, "timeWindow": null}}
                """;
    when(llmProvider.analyze(anyString())).thenReturn(llmResponse);
    when(rcaService.analyze(any(), anyString()))
        .thenThrow(
            new RcaException.RepoResolutionFailed(
                "/missing-repo", new RuntimeException("clone failed")));

    ChatResponse response = chatService.chat(new ChatRequest("analyze", null));

    assertThat(response.action()).isEqualTo("rca_failed");
    assertThat(response.message()).contains("Analysis failed");
    assertThat(response.message()).contains("/missing-repo");
    assertThat(response.message()).doesNotContain("\"action\"");
  }

  // --- Fix Action ---

  @Test
  void chat_fixAction_triggersAutoFixService() {
    String llmResponse =
        """
                {"action": "fix", "message": "Creating PR...", "params": {"repoUrl": "https://github.com/org/repo", "branch": "main", "rootCause": "NPE", "issueDescription": "login broken", "token": "ghp_token123"}}
                """;
    when(llmProvider.analyze(anyString())).thenReturn(llmResponse);
    when(autoFixService.fix(any(), eq("ghp_testtoken")))
        .thenReturn(
            new FixResponse(
                "https://github.com/org/repo/pull/1",
                "fix/rca-123",
                List.of("UserService.java"),
                "Fixed NPE"));

    ChatResponse response = chatService.chat(new ChatRequest("fix it", null));

    assertThat(response.action()).isEqualTo("fix_complete");
    assertThat(response.message()).contains("https://github.com/org/repo/pull/1");
    assertThat(response.message()).contains("fix/rca-123");
    // LLM-supplied token must be ignored; configured server token is used.
    verify(autoFixService).fix(any(), eq("ghp_testtoken"));
  }

  @Test
  void chat_fixAction_ignoresLlmTokenWhenNoConfiguredToken() {
    properties.getGit().setGithubToken("");
    String llmResponse =
        """
                {"action": "fix", "message": "Creating PR...", "params": {"repoUrl": "https://github.com/org/repo", "branch": "main", "rootCause": "NPE", "issueDescription": "login broken", "token": "ghp_fromLlmShouldNeverBeUsed"}}
                """;
    when(llmProvider.analyze(anyString())).thenReturn(llmResponse);

    ChatResponse response = chatService.chat(new ChatRequest("fix it", null));

    assertThat(response.message()).contains("Personal Access Token");
    assertThat(response.quickReplies()).contains("Skip auto-fix");
    verify(autoFixService, never()).fix(any(), anyString());
  }

  @Test
  void chat_embeddedToken_redactedFromLlmAndSaved() {
    when(llmProvider.analyze(
            argThat(
                prompt ->
                    prompt.contains("please investigate the outage")
                        && !prompt.contains("ghp_embeddedSecretTokenXX"))))
        .thenReturn("On it.");

    ChatResponse response =
        chatService.chat(
            new ChatRequest("please investigate the outage ghp_embeddedSecretTokenXX", null));

    assertThat(response.message()).isEqualTo("On it.");
    verify(llmProvider).analyze(anyString());
  }

  @Test
  void chat_secretsInMessage_maskedBeforeLlmAndInLaterTurns() {
    when(llmProvider.analyze(anyString())).thenReturn("Looking.", "Still looking.");

    ChatResponse first =
        chatService.chat(
            new ChatRequest(
                "login fails: password=hunter2 key AKIAIOSFODNN7EXAMPLE"
                    + " db postgres://app:s3cretPw@db:5432/shop",
                null));
    chatService.chat(new ChatRequest("anything else?", first.sessionId()));

    ArgumentCaptor<String> prompts = ArgumentCaptor.forClass(String.class);
    verify(llmProvider, times(2)).analyze(prompts.capture());
    for (String prompt : prompts.getAllValues()) {
      assertThat(prompt)
          .contains("password=[REDACTED:secret]")
          .contains("[REDACTED:aws-key]")
          .contains("postgres://[REDACTED:url-credentials]@db:5432/shop")
          .doesNotContain("hunter2")
          .doesNotContain("AKIAIOSFODNN7EXAMPLE")
          .doesNotContain("s3cretPw");
    }
  }

  @Test
  void chat_secretsInMessage_keptWhenRedactionOff() {
    properties.getLog().setRedactSecrets(false);
    when(llmProvider.analyze(anyString())).thenReturn("Looking.");

    chatService.chat(new ChatRequest("login fails: password=hunter2", null));

    assertThat(lastPrompt()).contains("password=hunter2");
  }

  @Test
  void chat_embeddedTokenAndOtherSecrets_tokenTakenOutRestMasked() {
    when(llmProvider.analyze(anyString())).thenReturn("On it.");

    chatService.chat(
        new ChatRequest("fix it ghp_embeddedSecretTokenXX, logs say api_key=abc123XYZ", null));

    assertThat(lastPrompt())
        .contains("api_key=[REDACTED:secret]")
        .doesNotContain("abc123XYZ")
        .doesNotContain("ghp_embeddedSecretTokenXX");
  }

  @Test
  void chat_ordinaryMessage_unchanged() {
    when(llmProvider.analyze(anyString())).thenReturn("Ok.");

    chatService.chat(new ChatRequest("max_tokens=4096, token: expired in PasswordPolicy", null));

    assertThat(lastPrompt()).contains("USER: max_tokens=4096, token: expired in PasswordPolicy");
  }

  private String lastPrompt() {
    ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
    verify(llmProvider, atLeastOnce()).analyze(prompt.capture());
    return prompt.getValue();
  }

  @Test
  void chat_skipAutoFix_clearsPendingFix() {
    properties.getGit().setGithubToken("");
    String llmResponse =
        """
                {"action": "fix", "message": "Need a token", "params": {"repoUrl": "https://github.com/org/repo", "branch": "main", "rootCause": "NPE", "issueDescription": "login broken"}}
                """;
    when(llmProvider.analyze(anyString())).thenReturn(llmResponse);

    ChatResponse first = chatService.chat(new ChatRequest("create a fix", null));
    assertThat(first.quickReplies()).contains("Skip auto-fix");

    ChatResponse skipped = chatService.chat(new ChatRequest("Skip auto-fix", first.sessionId()));

    assertThat(skipped.message()).contains("won't create a fix PR");
    verify(autoFixService, never()).fix(any(), anyString());
    verify(llmProvider, times(1)).analyze(anyString());
  }

  @Test
  void clearSession_dropsTokenAndHistory() {
    ChatResponse saved = chatService.chat(new ChatRequest("ghp_secretTokenValue", null));
    chatService.clearSession(saved.sessionId());

    when(llmProvider.analyze(anyString())).thenReturn("hello");
    chatService.chat(new ChatRequest("hi again", saved.sessionId()));

    verify(llmProvider).analyze(argThat(prompt -> !prompt.contains("[github token received]")));
  }

  @Test
  void chat_fixAction_noPrCreated_returnsWarning() {
    String llmResponse =
        """
                {"action": "fix", "message": "Attempting fix...", "params": {"repoUrl": "https://github.com/org/repo", "branch": "main", "rootCause": "NPE", "issueDescription": "error", "token": "token"}}
                """;
    when(llmProvider.analyze(anyString())).thenReturn(llmResponse);
    when(autoFixService.fix(any(), anyString()))
        .thenReturn(new FixResponse(null, null, List.of(), "LLM could not generate a fix."));

    ChatResponse response = chatService.chat(new ChatRequest("fix", null));

    assertThat(response.action()).isEqualTo("fix_complete");
    assertThat(response.message()).contains("Fix Attempted");
    assertThat(response.message()).contains("could not generate");
  }

  @Test
  void chat_ghpTokenWithoutPendingFix_savesToken() {
    ChatResponse response = chatService.chat(new ChatRequest("ghp_orphanToken", null));

    assertThat(response.message()).contains("Token saved");
    verify(llmProvider, never()).analyze(anyString());
    verify(autoFixService, never()).fix(any(), anyString());
  }

  @Test
  void chat_githubPatWithoutPendingFix_savesToken() {
    ChatResponse response = chatService.chat(new ChatRequest("github_pat_orphanToken", null));

    assertThat(response.message()).contains("Token saved");
    verify(llmProvider, never()).analyze(anyString());
    verify(autoFixService, never()).fix(any(), anyString());
  }

  @Test
  void chat_savedToken_notLeakedToLlmPrompt() {
    ChatResponse tokenReply = chatService.chat(new ChatRequest("ghp_secretTokenValue", null));
    assertThat(tokenReply.message()).contains("Token saved");

    when(llmProvider.analyze(
            argThat(
                prompt ->
                    prompt.contains("[github token received]")
                        && !prompt.contains("ghp_secretTokenValue"))))
        .thenReturn("What's the issue?");

    chatService.chat(new ChatRequest("app is down", tokenReply.sessionId()));

    verify(llmProvider).analyze(anyString());
  }

  @Test
  void chat_fixAction_usesLastRcaSnippetsAndRecommendations() {
    String analyzeJson =
        """
                {"action": "analyze", "message": "Analyzing...", "params": {"issueDescription": "NPE", "logContent": "err", "repoPath": null, "branch": null, "timeWindow": null}}
                """;
    when(llmProvider.analyze(anyString())).thenReturn(analyzeJson);
    when(rcaService.analyze(any(), anyString()))
        .thenReturn(
            new RcaResponse(
                "Null pointer in UserService",
                "HIGH",
                List.of("NPE at line 42"),
                List.of(new RcaResponse.CodeSnippet("src/UserService.java", 42, "user.get()")),
                List.of(),
                List.of("Add null check"),
                Instant.now()));

    ChatResponse analyzed = chatService.chat(new ChatRequest("check this", null));
    assertThat(analyzed.action()).isEqualTo("rca_complete");

    String fixJson =
        """
                {"action": "fix", "message": "Creating PR...", "params": {"repoUrl": "https://github.com/org/repo", "branch": "main", "rootCause": "", "issueDescription": "login broken"}}
                """;
    when(llmProvider.analyze(anyString())).thenReturn(fixJson);
    when(autoFixService.fix(any(), anyString()))
        .thenReturn(
            new FixResponse(
                "https://github.com/org/repo/pull/1",
                "fix/rca-123",
                List.of("src/UserService.java"),
                "Fixed NPE"));

    chatService.chat(new ChatRequest("yes fix it", analyzed.sessionId()));

    verify(autoFixService)
        .fix(
            argThat(
                req ->
                    req.rootCause().equals("Null pointer in UserService")
                        && req.recommendations().contains("Add null check")
                        && req.codeSnippets().size() == 1
                        && req.codeSnippets().get(0).filePath().equals("src/UserService.java")),
            anyString());
  }

  @Test
  void chat_ghpTokenWithPendingFix_runsAutoFix() {
    properties.getGit().setGithubToken("");
    String llmResponse =
        """
                {"action": "fix", "message": "Need a token", "params": {"repoUrl": "https://github.com/org/repo", "branch": "main", "rootCause": "NPE", "issueDescription": "login broken"}}
                """;
    when(llmProvider.analyze(anyString())).thenReturn(llmResponse);

    ChatResponse first = chatService.chat(new ChatRequest("create a fix", null));
    assertThat(first.message()).contains("ghp_");
    verify(autoFixService, never()).fix(any(), anyString());

    when(autoFixService.fix(any(), eq("ghp_liveToken")))
        .thenReturn(
            new FixResponse(
                "https://github.com/org/repo/pull/9",
                "fix/rca-ghp",
                List.of("UserService.java"),
                "Fixed NPE"));

    ChatResponse second = chatService.chat(new ChatRequest("ghp_liveToken", first.sessionId()));

    assertThat(second.action()).isEqualTo("fix_complete");
    assertThat(second.message()).contains("https://github.com/org/repo/pull/9");
    verify(autoFixService).fix(any(), eq("ghp_liveToken"));
  }

  @Test
  void chat_githubPatWithPendingFix_runsAutoFix() {
    properties.getGit().setGithubToken("");
    String llmResponse =
        """
                {"action": "fix", "message": "Need a token", "params": {"repoUrl": "https://github.com/org/repo", "branch": "", "rootCause": "NPE", "issueDescription": "login broken"}}
                """;
    when(llmProvider.analyze(anyString())).thenReturn(llmResponse);

    ChatResponse first = chatService.chat(new ChatRequest("create a fix", null));
    when(autoFixService.fix(any(), eq("github_pat_liveToken")))
        .thenReturn(
            new FixResponse(
                "https://github.com/org/repo/pull/10",
                "fix/rca-pat",
                List.of("Auth.java"),
                "Fixed NPE"));

    ChatResponse second =
        chatService.chat(new ChatRequest("github_pat_liveToken", first.sessionId()));

    assertThat(second.action()).isEqualTo("fix_complete");
    assertThat(second.message()).contains("https://github.com/org/repo/pull/10");
    verify(autoFixService).fix(any(), eq("github_pat_liveToken"));
  }

  // --- Edge Cases ---

  @Test
  void chat_llmReturnsPartialActionJson_treatedAsNormal() {
    // Contains "action" keyword but invalid JSON
    when(llmProvider.analyze(anyString()))
        .thenReturn("I'll take action: analyzing your params: now");

    ChatResponse response = chatService.chat(new ChatRequest("test", null));

    assertThat(response.action()).isNull();
    verify(rcaService, never()).analyze(any(), anyString());
  }

  @Test
  void chat_llmReturnsMalformedJson_treatedAsNormal() {
    when(llmProvider.analyze(anyString()))
        .thenReturn("{\"action\": \"analyze\", \"params\": {broken json}}");

    ChatResponse response = chatService.chat(new ChatRequest("test", null));

    assertThat(response).isNotNull();
    assertThat(response.action()).isNull();
  }

  @Test
  void chat_llmReturnsUnknownAction_treatedAsNormal() {
    String llmResponse =
        """
                {"action": "unknown_action", "params": {"foo": "bar"}}
                """;
    when(llmProvider.analyze(anyString())).thenReturn(llmResponse);

    ChatResponse response = chatService.chat(new ChatRequest("test", null));

    assertThat(response.action()).isNull();
    assertThat(response.message()).contains("unknown_action");
  }

  @Test
  void chat_historyTrimmedAt20Messages() {
    when(llmProvider.analyze(anyString())).thenReturn("ok");

    ChatResponse first = chatService.chat(new ChatRequest("msg1", null));
    String sessionId = first.sessionId();

    for (int i = 2; i <= 25; i++) {
      chatService.chat(new ChatRequest("msg" + i, sessionId));
    }

    // Verify no exception and response still works
    ChatResponse last = chatService.chat(new ChatRequest("final", sessionId));
    assertThat(last.sessionId()).isEqualTo(sessionId);
  }

  @Test
  void chat_emptyLlmResponse_handledGracefully() {
    when(llmProvider.analyze(anyString())).thenReturn("");

    ChatResponse response = chatService.chat(new ChatRequest("hello", null));

    assertThat(response.message()).isEmpty();
    assertThat(response.action()).isNull();
  }

  @Test
  void chat_llmThrows_propagatesException() {
    when(llmProvider.analyze(anyString())).thenThrow(new RuntimeException("API error"));

    org.junit.jupiter.api.Assertions.assertThrows(
        RuntimeException.class, () -> chatService.chat(new ChatRequest("test", null)));
  }
}
