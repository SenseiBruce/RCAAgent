package com.rca.agent.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.rca.agent.config.RcaProperties;
import com.rca.agent.config.RcaProperties.HistoryProperties;
import com.rca.agent.fix.AutoFixService;
import com.rca.agent.history.AnalysisHistoryService;
import com.rca.agent.history.FeedbackVerdict;
import com.rca.agent.llm.LlmProvider;
import com.rca.agent.model.RcaRequest;
import com.rca.agent.model.RcaResponse;
import com.rca.agent.service.RcaService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ChatServiceSeenBeforeTest {

  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-11-03T19:00:00Z"), ZoneOffset.UTC);
  private static final String POOL_ISSUE = "Checkout requests time out under load";
  private static final String POOL_CAUSE =
      "HikariPool connection pool exhausted by a slow report query";
  private static final String ANALYZE =
      "{\"action\": \"analyze\", \"message\": \"Go\", \"params\": {\"issueDescription\": \"x\"}}";

  private LlmProvider llm;
  private RcaService rcaService;
  private AnalysisHistoryService history;
  private ChatService chat;

  @BeforeEach
  void setUp() {
    llm = mock(LlmProvider.class);
    rcaService = mock(RcaService.class);
    history = new AnalysisHistoryService(new HistoryProperties(), CLOCK);
    chat =
        new ChatService(
            llm, rcaService, mock(AutoFixService.class), new RcaProperties(), null, history);
  }

  private String savePast(String description, String rootCause) {
    return history.save(request(description), response(rootCause), "api").analysisId();
  }

  private static RcaRequest request(String description) {
    return new RcaRequest(description, null, null, null, null, null);
  }

  private static RcaResponse response(String rootCause) {
    return new RcaResponse(
        rootCause,
        "HIGH",
        List.of(),
        List.of(),
        List.of(),
        List.of("Raise the pool size"),
        Instant.parse("2026-11-03T19:00:00Z"));
  }

  /** Has the chat analyze an issue; the analysis is saved to the history like a real one. */
  private ChatResponse analyze(String description, String rootCause) {
    when(llm.analyze(anyString())).thenReturn(ANALYZE);
    when(rcaService.analyze(any(RcaRequest.class), eq("chat")))
        .thenAnswer(inv -> history.save(request(description), response(rootCause), "chat"));
    return chat.chat(new ChatRequest("checkout is timing out", null));
  }

  @Test
  void analysisLikeAPastIncident_offersSeenBeforeAndListsIt() {
    String pastId = savePast(POOL_ISSUE, POOL_CAUSE);
    history.recordFeedback(pastId, FeedbackVerdict.CORRECT, "Report query moved to a replica");
    savePast("Login returns 500 after deploy", "NullPointerException in UserService");

    ChatResponse done = analyze(POOL_ISSUE, POOL_CAUSE);

    assertThat(done.action()).isEqualTo("rca_complete");
    assertThat(done.quickReplies()).endsWith(ChatService.SEEN_BEFORE_REPLY);

    ChatResponse seen = chat.chat(new ChatRequest(ChatService.SEEN_BEFORE_REPLY, done.sessionId()));

    assertThat(seen.message())
        .contains("Seen before")
        .contains("This reads like one past incident")
        .contains(
            "- **"
                + POOL_ISSUE
                + "** (2026-11-03) — root cause then: "
                + POOL_CAUSE
                + " (reviewed: correct, analysis `"
                + pastId
                + "`)")
        .doesNotContain("Login returns 500");
    assertThat(seen.quickReplies()).contains("✅ Yes, create a fix PR");
    verify(llm, times(1)).analyze(anyString());
  }

  @Test
  void analysisUnlikeAnyPastIncident_hasNoSeenBeforeReply() {
    savePast("Login returns 500 after deploy", "NullPointerException in UserService");

    ChatResponse done = analyze(POOL_ISSUE, POOL_CAUSE);

    assertThat(done.quickReplies())
        .containsExactly("✅ Yes, create a fix PR", "❌ No thanks", "📝 More details");
  }

  @Test
  void seenBeforeTypedAfterAnalysis_withNothingAlike_saysSo() {
    ChatResponse done = analyze(POOL_ISSUE, POOL_CAUSE);

    ChatResponse seen = chat.chat(new ChatRequest("have we seen this before?", done.sessionId()));

    assertThat(seen.message()).contains("haven't seen an incident like this one");
    verify(llm, times(1)).analyze(anyString());
  }

  @Test
  void seenBeforeWithNoAnalysisYet_goesToTheModel() {
    when(llm.analyze(anyString())).thenReturn("Tell me about the issue first.");

    ChatResponse reply = chat.chat(new ChatRequest("seen before?", null));

    assertThat(reply.message()).isEqualTo("Tell me about the issue first.");
  }

  @Test
  void withoutHistory_noSeenBeforeReply() {
    ChatService noHistory =
        new ChatService(llm, rcaService, mock(AutoFixService.class), new RcaProperties());
    when(llm.analyze(anyString())).thenReturn(ANALYZE);
    when(rcaService.analyze(any(RcaRequest.class), eq("chat")))
        .thenReturn(response(POOL_CAUSE).withAnalysisId("a1"));

    ChatResponse done = noHistory.chat(new ChatRequest("checkout is timing out", null));

    assertThat(done.quickReplies()).doesNotContain(ChatService.SEEN_BEFORE_REPLY);
  }
}
