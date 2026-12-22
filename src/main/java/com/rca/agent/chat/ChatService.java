package com.rca.agent.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rca.agent.alert.AlertEvent;
import com.rca.agent.alert.GitHubRunAnalyzer;
import com.rca.agent.alert.GitHubRunException;
import com.rca.agent.analyzer.log.SecretRedactor;
import com.rca.agent.config.RcaProperties;
import com.rca.agent.fix.AutoFixException;
import com.rca.agent.fix.AutoFixService;
import com.rca.agent.fix.FixRequest;
import com.rca.agent.fix.FixResponse;
import com.rca.agent.history.AnalysisHistoryService;
import com.rca.agent.history.FeedbackVerdict;
import com.rca.agent.history.SimilarAnalysis;
import com.rca.agent.llm.LlmProvider;
import com.rca.agent.model.RcaRequest;
import com.rca.agent.model.RcaResponse;
import com.rca.agent.service.RcaService;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class ChatService {

  private static final Logger log = LoggerFactory.getLogger(ChatService.class);
  private static final int MAX_HISTORY = 20;

  /** Quick replies offered after an analysis. */
  private static final List<String> AFTER_ANALYSIS_REPLIES =
      List.of("✅ Yes, create a fix PR", "❌ No thanks", "📝 More details");

  /** Quick reply offered after an analysis that reads like saved past incidents. */
  static final String SEEN_BEFORE_REPLY = "🕘 Seen before?";

  /** Most past incidents listed for "Seen before?". */
  static final int MAX_SEEN_BEFORE = 3;

  /** How alike a past incident must read to be listed for "Seen before?". */
  static final double SEEN_BEFORE_SIMILARITY = 0.3;

  /** Matches classic PATs (ghp_) and fine-grained PATs (github_pat_). */
  private static final Pattern GITHUB_TOKEN =
      Pattern.compile("\\b(ghp_[A-Za-z0-9_]{8,}|github_pat_[A-Za-z0-9_]{8,})\\b");

  private final LlmProvider llmProvider;
  private final RcaService rcaService;
  private final AutoFixService autoFixService;
  private final RcaProperties properties;
  private final GitHubRunAnalyzer runAnalyzer;
  private final AnalysisHistoryService analysisHistory;
  private final ObjectMapper objectMapper = new ObjectMapper();
  private final ConcurrentHashMap<String, List<ChatMessage>> sessions = new ConcurrentHashMap<>();
  private final ConcurrentHashMap<String, String> sessionTokens = new ConcurrentHashMap<>();
  private final ConcurrentHashMap<String, JsonNode> pendingFixes = new ConcurrentHashMap<>();
  private final ConcurrentHashMap<String, RcaResponse> lastRcaBySession = new ConcurrentHashMap<>();
  // Repository and branch of the run a pasted link named, so a fix goes there.
  private final ConcurrentHashMap<String, RunTarget> runTargetBySession = new ConcurrentHashMap<>();

  public ChatService(
      LlmProvider llmProvider,
      RcaService rcaService,
      AutoFixService autoFixService,
      RcaProperties properties) {
    this(llmProvider, rcaService, autoFixService, properties, null);
  }

  /**
   * Creates the chat service.
   *
   * @param llmProvider the model to chat with
   * @param rcaService runs analyses
   * @param autoFixService opens fix pull requests
   * @param properties application settings
   * @param runAnalyzer analyzes GitHub Actions run links pasted into the chat, or {@code null}
   */
  public ChatService(
      LlmProvider llmProvider,
      RcaService rcaService,
      AutoFixService autoFixService,
      RcaProperties properties,
      GitHubRunAnalyzer runAnalyzer) {
    this(llmProvider, rcaService, autoFixService, properties, runAnalyzer, null);
  }

  /**
   * Creates the chat service.
   *
   * @param llmProvider the model to chat with
   * @param rcaService runs analyses
   * @param autoFixService opens fix pull requests
   * @param properties application settings
   * @param runAnalyzer analyzes GitHub Actions run links pasted into the chat, or {@code null}
   * @param analysisHistory saved analyses, to list past incidents that read alike, or null
   */
  @Autowired
  public ChatService(
      LlmProvider llmProvider,
      RcaService rcaService,
      AutoFixService autoFixService,
      RcaProperties properties,
      GitHubRunAnalyzer runAnalyzer,
      AnalysisHistoryService analysisHistory) {
    this.llmProvider = llmProvider;
    this.rcaService = rcaService;
    this.autoFixService = autoFixService;
    this.properties = properties;
    this.runAnalyzer = runAnalyzer;
    this.analysisHistory = analysisHistory;
  }

  public void clearSession(String sessionId) {
    if (sessionId == null || sessionId.isBlank()) {
      return;
    }
    sessions.remove(sessionId);
    sessionTokens.remove(sessionId);
    pendingFixes.remove(sessionId);
    lastRcaBySession.remove(sessionId);
    runTargetBySession.remove(sessionId);
  }

  public ChatResponse chat(ChatRequest request) {
    String sessionId =
        request.sessionId() != null ? request.sessionId() : UUID.randomUUID().toString();
    List<ChatMessage> history = sessions.computeIfAbsent(sessionId, k -> new ArrayList<>());

    String userMsg = request.message().trim();

    if (isSkipAutoFix(userMsg)) {
      pendingFixes.remove(sessionId);
      history.add(ChatMessage.user(userMsg));
      String skipMsg = "Okay — I won't create a fix PR. Ask anytime if you change your mind.";
      history.add(ChatMessage.assistant(skipMsg));
      trimHistory(history);
      return ChatResponse.reply(skipMsg, sessionId, List.of("Investigate another issue", "Done"));
    }

    if (isMoreDetails(userMsg)) {
      RcaResponse lastRca = lastRcaBySession.get(sessionId);
      if (lastRca != null) {
        history.add(ChatMessage.user(userMsg));
        String detailMsg = formatRcaDetails(lastRca);
        history.add(ChatMessage.assistant(detailMsg));
        trimHistory(history);
        return ChatResponse.withRca(
            detailMsg,
            sessionId,
            "rca_details",
            withSeenBefore(
                List.of("✅ Yes, create a fix PR", "❌ No thanks", "Investigate another issue"),
                lastRca),
            ChatResponse.RcaCard.from(lastRca));
      }
    }

    if (isSeenBefore(userMsg)) {
      RcaResponse lastRca = lastRcaBySession.get(sessionId);
      if (lastRca != null && analysisHistory != null && lastRca.analysisId() != null) {
        history.add(ChatMessage.user(userMsg));
        String seenMsg = formatSeenBefore(seenBefore(lastRca));
        history.add(ChatMessage.assistant(seenMsg));
        trimHistory(history);
        return ChatResponse.reply(
            seenMsg,
            sessionId,
            List.of("✅ Yes, create a fix PR", "📝 More details", "Investigate another issue"));
      }
    }

    // Extract PATs before history so secrets are never stored or sent to the LLM.
    Optional<String> extractedToken = extractGithubToken(userMsg);
    if (extractedToken.isPresent()) {
      String token = extractedToken.get();
      sessionTokens.put(sessionId, token);
      String withoutToken = redactGithubTokens(userMsg).trim();
      if (withoutToken.isEmpty()) {
        history.add(ChatMessage.user("[github token received]"));
        trimHistory(history);
        JsonNode pendingFix = pendingFixes.remove(sessionId);
        if (pendingFix != null) {
          history.add(ChatMessage.assistant("Token received. Creating the fix PR now..."));
          FixRequest fixRequest = buildFixRequest(pendingFix, sessionId);
          String resultMessage;
          try {
            FixResponse fixResponse = autoFixService.fix(fixRequest, token);
            resultMessage = formatFixResult(fixResponse);
          } catch (AutoFixException e) {
            resultMessage = "## ⚠️ Fix Attempted\n\n" + e.getMessage();
          }
          history.add(ChatMessage.assistant(resultMessage));
          return ChatResponse.withAction(
              "Token received. Creating the fix PR now...\n\n" + resultMessage,
              sessionId,
              "fix_complete",
              List.of("Investigate another issue", "Done"));
        }
        history.add(
            ChatMessage.assistant("Token saved. I'll use it when you ask me to fix something."));
        return ChatResponse.reply(
            "Token saved. I'll use it when you ask me to fix something.", sessionId);
      }
      // Token embedded in a longer message — keep the text, drop the secret.
      userMsg = withoutToken;
    }

    // Other secrets pasted into the chat (log lines with API keys, passwords, connection strings)
    // are masked before they are kept in the history, which is sent to the LLM on every turn.
    userMsg = redactSecrets(userMsg);

    history.add(ChatMessage.user(userMsg));
    trimHistory(history);

    Optional<String> runLink =
        runAnalyzer == null ? Optional.empty() : runAnalyzer.findRunLink(userMsg);
    if (runLink.isPresent()) {
      return analyzeRunLink(runLink.get(), sessionId, history);
    }

    String systemPrompt = buildSystemPrompt();
    String conversationContext = buildConversationContext(history);
    String fullPrompt = systemPrompt + "\n\n" + conversationContext;

    String llmResponse = llmProvider.analyze(fullPrompt);

    // Check if LLM decided to execute an action
    ChatResponse response = checkForAction(llmResponse, sessionId, history);
    if (response != null) return response;

    history.add(ChatMessage.assistant(llmResponse));
    List<String> quickReplies = suggestQuickReplies(llmResponse, history);
    return ChatResponse.reply(llmResponse, sessionId, quickReplies);
  }

  /**
   * Analyzes a GitHub Actions run whose link was pasted into the chat, without asking the model
   * first, since the link already says what to analyze.
   */
  private ChatResponse analyzeRunLink(String link, String sessionId, List<ChatMessage> history) {
    String message;
    try {
      GitHubRunAnalyzer.RunAnalysis result = runAnalyzer.analyzeRun(link);
      RcaResponse rca = result.response();
      AlertEvent event = result.event();
      lastRcaBySession.put(sessionId, rca);
      runTargetBySession.put(sessionId, new RunTarget(event.repo(), event.branch()));
      String intro = "I read that run from GitHub: " + event.issueDescription() + ".";
      message = intro + "\n\n" + formatRcaResult(rca);
      StringBuilder remembered =
          new StringBuilder(intro).append(" Repository: ").append(event.repo());
      if (event.branch() != null) remembered.append(", branch ").append(event.branch());
      history.add(ChatMessage.assistant(remembered + ".\n\n" + formatRcaResult(rca)));
      trimHistory(history);
      return ChatResponse.withRca(
          message,
          sessionId,
          "rca_complete",
          withSeenBefore(AFTER_ANALYSIS_REPLIES, rca),
          ChatResponse.RcaCard.from(rca));
    } catch (GitHubRunException | IllegalArgumentException e) {
      message = "## ⚠️ I couldn't analyze that run\n\n" + e.getMessage();
    } catch (RuntimeException e) {
      log.warn("Run link analysis failed: {}", e.getMessage());
      message = "## ⚠️ Analysis failed\n\n" + e.getMessage();
    }
    history.add(ChatMessage.assistant(message));
    trimHistory(history);
    return ChatResponse.withAction(
        message, sessionId, "rca_failed", List.of("📋 Paste logs", "Investigate another issue"));
  }

  private List<String> suggestQuickReplies(String llmResponse, List<ChatMessage> history) {
    String lower = llmResponse.toLowerCase();

    // After greeting / first message
    if (history.size() <= 2) {
      return List.of("🔍 Investigate an issue", "📋 Paste logs");
    }

    // When bot asks for logs
    if (lower.contains("log")
        && (lower.contains("share") || lower.contains("paste") || lower.contains("provide"))) {
      return List.of("📋 I'll paste logs", "📁 I have a log file path", "⏭️ Skip logs");
    }

    // When asking about time window
    if (lower.contains("time") && (lower.contains("window") || lower.contains("when"))) {
      return List.of("Last 1h", "Last 6h", "Last 24h", "Last 7d");
    }

    // Generic fallback
    return List.of();
  }

  private ChatResponse checkForAction(
      String llmResponse, String sessionId, List<ChatMessage> history) {
    try {
      if (llmResponse.contains("\"action\":") && llmResponse.contains("\"params\":")) {
        String json = extractJson(llmResponse);
        JsonNode node = objectMapper.readTree(json);
        String action = node.path("action").asText("");

        if ("analyze".equals(action)) {
          JsonNode params = node.path("params");
          String repoPath = params.path("repoPath").asText(null);
          if (repoPath == null || repoPath.isBlank()) {
            repoPath = properties.getGit().getRepoUrl();
          }
          String branch = params.path("branch").asText(null);
          if (branch == null || branch.isBlank()) {
            branch = properties.getGit().getDefaultBranch();
          }
          RcaRequest rcaRequest =
              new RcaRequest(
                  params.path("issueDescription").asText(""),
                  params.path("logFilePath").asText(null),
                  params.path("logContent").asText(null),
                  repoPath,
                  branch,
                  params.path("timeWindow").asText(null));

          String userMessage = node.path("message").asText("I'll analyze this now...");
          history.add(ChatMessage.assistant(userMessage));

          String resultMessage;
          ChatResponse.RcaCard rcaCard = null;
          RcaResponse rcaResponse = null;
          try {
            rcaResponse = rcaService.analyze(rcaRequest, "chat");
            lastRcaBySession.put(sessionId, rcaResponse);
            runTargetBySession.remove(sessionId);
            resultMessage = formatRcaResult(rcaResponse);
            rcaCard = ChatResponse.RcaCard.from(rcaResponse);
          } catch (Exception e) {
            log.warn("RCA action failed: {}", e.getMessage());
            resultMessage = "## ⚠️ Analysis failed\n\n" + e.getMessage();
          }
          history.add(ChatMessage.assistant(resultMessage));

          boolean failed = resultMessage.startsWith("## ⚠️ Analysis failed");
          String combined = userMessage + "\n\n" + resultMessage;
          if (failed || rcaCard == null) {
            return ChatResponse.withAction(
                combined, sessionId, "rca_failed", List.of("Try another path", "Paste logs"));
          }
          return ChatResponse.withRca(
              combined,
              sessionId,
              "rca_complete",
              withSeenBefore(AFTER_ANALYSIS_REPLIES, rcaResponse),
              rcaCard);
        }

        if ("fix".equals(action)) {
          JsonNode params = node.path("params");
          // Never trust LLM-supplied tokens — only session paste or server config.
          String token = "";
          String sessionToken = sessionTokens.get(sessionId);
          if (sessionToken != null && !sessionToken.isBlank()) {
            token = sessionToken;
          }
          if (token.isBlank()) {
            String configToken = properties.getGit().getGithubToken();
            if (configToken != null && !configToken.isBlank()) {
              token = configToken;
            }
          }

          if (token.isBlank()) {
            String msg =
                "I need a GitHub Personal Access Token to push the fix and create a PR. Please paste your token (starts with ghp_ or github_pat_).";
            history.add(ChatMessage.assistant(msg));
            pendingFixes.put(sessionId, params);
            return ChatResponse.reply(msg, sessionId, List.of("Skip auto-fix"));
          }

          FixRequest fixRequest = buildFixRequest(params, sessionId);

          String resultMessage;
          try {
            FixResponse fixResponse = autoFixService.fix(fixRequest, token);
            resultMessage = formatFixResult(fixResponse);
          } catch (AutoFixException e) {
            resultMessage = "## ⚠️ Fix Attempted\n\n" + e.getMessage();
          }
          history.add(ChatMessage.assistant(resultMessage));

          return ChatResponse.withAction(
              resultMessage,
              sessionId,
              "fix_complete",
              List.of("Investigate another issue", "Done"));
        }
      }
    } catch (Exception e) {
      log.debug("Response is not an action: {}", e.getMessage());
    }
    return null;
  }

  private FixRequest buildFixRequest(JsonNode params, String sessionId) {
    RunTarget runTarget = runTargetBySession.get(sessionId);
    String repoUrl = params.path("repoUrl").asText("");
    if (repoUrl.isBlank() && runTarget != null && notBlank(runTarget.repoUrl())) {
      repoUrl = runTarget.repoUrl();
    }
    if (repoUrl.isBlank() && properties.getGit().getRepoUrl() != null) {
      repoUrl = properties.getGit().getRepoUrl();
    }
    String fixBranch = params.path("branch").asText("");
    if (fixBranch.isBlank() && runTarget != null && notBlank(runTarget.branch())) {
      fixBranch = runTarget.branch();
    }
    if (fixBranch.isBlank()) {
      fixBranch = properties.getGit().getDefaultBranch();
    }

    RcaResponse lastRca = lastRcaBySession.get(sessionId);
    String rootCause = params.path("rootCause").asText("");
    String issueDescription = params.path("issueDescription").asText("");
    List<String> recommendations = List.of();
    List<FixRequest.CodeSnippetRef> snippets = List.of();

    if (lastRca != null) {
      if (rootCause.isBlank() && lastRca.rootCause() != null) {
        rootCause = lastRca.rootCause();
      }
      if (lastRca.recommendations() != null) {
        recommendations = lastRca.recommendations();
      }
      if (lastRca.codeSnippets() != null) {
        snippets =
            lastRca.codeSnippets().stream()
                .map(s -> new FixRequest.CodeSnippetRef(s.filePath(), s.lineNumber(), s.snippet()))
                .toList();
      }
    }

    return new FixRequest(
        repoUrl, fixBranch, rootCause, recommendations, snippets, issueDescription);
  }

  private static boolean notBlank(String value) {
    return value != null && !value.isBlank();
  }

  /** Where the run named by a pasted link lives. */
  private record RunTarget(String repoUrl, String branch) {}

  private String buildSystemPrompt() {
    return """
                You are an RCA (Root Cause Analysis) assistant. You help users investigate production issues by analyzing logs and git history.

                Your capabilities:
                1. ANALYZE — Perform root cause analysis given: issue description and logs (content or file path)
                2. FIX — Generate an auto-fix PR based on the root cause analysis

                IMPORTANT: The git repository and branch are already configured. Do NOT ask the user for those.
                A GitHub token may already be configured on the server. Never put tokens in JSON params —
                the app collects tokens separately when needed.

                CONVERSATION RULES:
                - Be concise and helpful
                - Ask for information you need to perform analysis (minimum: issue description)
                - Do NOT ask for repo URL or branch — these are pre-configured
                - Do NOT ask the user to paste a GitHub token into chat unless they want an auto-fix and no token is available (the app handles that prompt)
                - When you have enough context to analyze, respond with a JSON action block

                WHEN READY TO ANALYZE, respond with ONLY this JSON (no other text):
                {"action": "analyze", "message": "your brief message to user", "params": {"issueDescription": "...", "logContent": "...", "timeWindow": "..."}}

                WHEN READY TO FIX, respond with ONLY this JSON (no other text):
                {"action": "fix", "message": "your brief message", "params": {"rootCause": "...", "issueDescription": "..."}}

                For params you don't have, use null. Only trigger actions when you have at minimum the issue description.
                If the user is just chatting or asking questions, respond normally without JSON.
                """;
  }

  private static boolean isSkipAutoFix(String message) {
    String normalized = message.trim().toLowerCase(Locale.ROOT);
    return normalized.equals("skip auto-fix")
        || normalized.equals("skip autofix")
        || normalized.equals("❌ no thanks")
        || normalized.equals("no thanks");
  }

  private static boolean isMoreDetails(String message) {
    String normalized = message.trim().toLowerCase(Locale.ROOT);
    return normalized.equals("📝 more details")
        || normalized.equals("more details")
        || normalized.equals("more detail");
  }

  private static boolean isSeenBefore(String message) {
    String normalized = message.trim().toLowerCase(Locale.ROOT);
    return normalized.equals(SEEN_BEFORE_REPLY.toLowerCase(Locale.ROOT))
        || normalized.equals("seen before?")
        || normalized.equals("seen before")
        || normalized.equals("have we seen this before?")
        || normalized.equals("have we seen this before");
  }

  /** Saved past incidents that read like an analysis, most alike first. */
  private List<SimilarAnalysis> seenBefore(RcaResponse rca) {
    if (analysisHistory == null || rca == null || rca.analysisId() == null) return List.of();
    try {
      List<SimilarAnalysis> similar =
          analysisHistory.similarTo(rca.analysisId(), MAX_SEEN_BEFORE).orElse(List.of());
      return similar.stream().filter(s -> s.score() >= SEEN_BEFORE_SIMILARITY).toList();
    } catch (RuntimeException e) {
      log.warn("Could not look up similar incidents for the chat: {}", e.getMessage());
      return List.of();
    }
  }

  /** Adds the "Seen before?" quick reply when an analysis reads like a saved past incident. */
  private List<String> withSeenBefore(List<String> quickReplies, RcaResponse rca) {
    if (seenBefore(rca).isEmpty()) return quickReplies;
    List<String> replies = new ArrayList<>(quickReplies);
    replies.add(SEEN_BEFORE_REPLY);
    return replies;
  }

  private static String formatSeenBefore(List<SimilarAnalysis> past) {
    if (past.isEmpty()) {
      return "I haven't seen an incident like this one in the saved analyses.";
    }
    StringBuilder sb = new StringBuilder("## 🕘 Seen before\n\n");
    if (past.size() == 1) {
      sb.append("This reads like one past incident:\n\n");
    } else {
      sb.append("This reads like ").append(past.size()).append(" past incidents:\n\n");
    }
    for (SimilarAnalysis s : past) {
      sb.append("- **").append(s.issueDescription()).append("**");
      if (s.createdAt() != null) {
        sb.append(" (").append(s.createdAt().atZone(ZoneOffset.UTC).toLocalDate()).append(')');
      }
      if (s.rootCause() != null && !s.rootCause().isBlank()) {
        sb.append(" — root cause then: ").append(s.rootCause());
      }
      sb.append(" (").append(reviewLabel(s.feedback()));
      sb.append(", analysis `").append(s.id()).append("`)\n");
    }
    sb.append("\nOpen one under Past analyses to see its review and postmortem draft.");
    return sb.toString();
  }

  private static String reviewLabel(FeedbackVerdict verdict) {
    if (verdict == null) return "not reviewed";
    return switch (verdict) {
      case CORRECT -> "reviewed: correct";
      case PARTIAL -> "reviewed: partly correct";
      case WRONG -> "reviewed: wrong";
    };
  }

  private static Optional<String> extractGithubToken(String message) {
    Matcher matcher = GITHUB_TOKEN.matcher(message);
    if (matcher.find()) {
      return Optional.of(matcher.group(1));
    }
    return Optional.empty();
  }

  private static String redactGithubTokens(String message) {
    return GITHUB_TOKEN.matcher(message).replaceAll("").replaceAll("\\s{2,}", " ").trim();
  }

  /**
   * Masks API keys, tokens, passwords and other secrets in a chat message, unless {@code
   * RCA_REDACT_SECRETS} is {@code false}.
   */
  private String redactSecrets(String message) {
    if (!properties.getLog().isRedactSecrets()) return message;
    SecretRedactor.Result result = SecretRedactor.redact(message);
    if (result.count() > 0) {
      log.info("Masked {} secret(s) in a chat message", result.count());
    }
    return result.text();
  }

  private String buildConversationContext(List<ChatMessage> history) {
    StringBuilder sb = new StringBuilder("CONVERSATION:\n");
    for (ChatMessage msg : history) {
      sb.append(msg.role().toUpperCase()).append(": ").append(msg.content()).append("\n\n");
    }
    return sb.toString();
  }

  private String formatRcaResult(RcaResponse response) {
    StringBuilder sb = new StringBuilder();
    sb.append("## 🔍 Root Cause Analysis Complete\n\n");
    sb.append("**Root Cause:** ").append(response.rootCause()).append("\n\n");
    sb.append("**Severity:** ").append(response.severity()).append("\n\n");

    if (response.evidenceFromLogs() != null && !response.evidenceFromLogs().isEmpty()) {
      sb.append("**Evidence:**\n");
      response.evidenceFromLogs().stream()
          .limit(5)
          .forEach(e -> sb.append("- ").append(e).append("\n"));
      sb.append("\n");
    }

    if (response.suspectCommits() != null && !response.suspectCommits().isEmpty()) {
      var top = response.suspectCommits().getFirst();
      sb.append("**Likely culprit:** `")
          .append(top.commitId())
          .append("` ")
          .append(top.message())
          .append(" (")
          .append(top.author())
          .append("), which ")
          .append(String.join(" and ", top.reasons()))
          .append("\n\n");
    }

    if (response.codeSnippets() != null && !response.codeSnippets().isEmpty()) {
      sb.append("**Code:**\n");
      response.codeSnippets().stream()
          .limit(3)
          .forEach(
              s ->
                  sb.append("- `")
                      .append(s.filePath())
                      .append(":")
                      .append(s.lineNumber())
                      .append("`\n"));
      sb.append("\n");
    }

    if (response.recommendations() != null && !response.recommendations().isEmpty()) {
      sb.append("**Recommendations:**\n");
      response.recommendations().forEach(r -> sb.append("- ").append(r).append("\n"));
      sb.append("\n");
    }

    if (response.relatedCommits() != null && !response.relatedCommits().isEmpty()) {
      sb.append("**Related Commits:**\n");
      response.relatedCommits().stream()
          .limit(5)
          .forEach(
              c ->
                  sb.append("- `")
                      .append(c.commitId())
                      .append("` ")
                      .append(c.message())
                      .append(" (")
                      .append(c.author())
                      .append(")\n"));
    }

    sb.append("\n---\nWould you like me to generate an auto-fix PR for this issue?");
    return sb.toString();
  }

  private String formatRcaDetails(RcaResponse response) {
    StringBuilder sb = new StringBuilder();
    sb.append("## 📝 Analysis details\n\n");
    sb.append(formatRcaResult(response).replace("## 🔍 Root Cause Analysis Complete\n\n", ""));
    if (response.codeSnippets() != null && !response.codeSnippets().isEmpty()) {
      sb.append("\n### Code snippets\n\n");
      for (RcaResponse.CodeSnippet snippet : response.codeSnippets()) {
        sb.append("**")
            .append(snippet.filePath())
            .append(":")
            .append(snippet.lineNumber())
            .append("**\n\n```\n")
            .append(snippet.snippet())
            .append("\n```\n\n");
      }
    }
    return sb.toString();
  }

  private String formatFixResult(FixResponse response) {
    if (response.pullRequestUrl() != null) {
      return "## ✅ Auto-Fix PR Created!\n\n**PR:** "
          + response.pullRequestUrl()
          + "\n**Branch:** "
          + response.branchName()
          + "\n**Files:** "
          + String.join(", ", response.filesChanged())
          + "\n\n"
          + response.summary();
    }
    return "## ⚠️ Fix Attempted\n\n" + response.summary();
  }

  private String extractJson(String response) {
    int start = response.indexOf("{");
    int end = response.lastIndexOf("}");
    if (start >= 0 && end > start) return response.substring(start, end + 1);
    return response;
  }

  private void trimHistory(List<ChatMessage> history) {
    while (history.size() > MAX_HISTORY) {
      history.remove(0);
    }
  }
}
