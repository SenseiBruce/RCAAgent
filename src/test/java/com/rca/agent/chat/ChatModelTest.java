package com.rca.agent.chat;

import static org.assertj.core.api.Assertions.assertThat;

import com.rca.agent.model.RcaResponse;
import com.rca.agent.model.RcaResponse.SuspectCommit;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class ChatModelTest {

  @Test
  void chatMessage_userFactory_setsRoleAndTimestamp() {
    ChatMessage msg = ChatMessage.user("hello");

    assertThat(msg.role()).isEqualTo("user");
    assertThat(msg.content()).isEqualTo("hello");
    assertThat(msg.timestamp()).isBeforeOrEqualTo(Instant.now());
  }

  @Test
  void chatMessage_assistantFactory_setsRole() {
    ChatMessage msg = ChatMessage.assistant("response");

    assertThat(msg.role()).isEqualTo("assistant");
    assertThat(msg.content()).isEqualTo("response");
  }

  @Test
  void chatResponse_reply_hasNoAction() {
    ChatResponse resp = ChatResponse.reply("hello", "session-1");

    assertThat(resp.message()).isEqualTo("hello");
    assertThat(resp.sessionId()).isEqualTo("session-1");
    assertThat(resp.action()).isNull();
    assertThat(resp.rca()).isNull();
  }

  @Test
  void chatResponse_withAction_includesAction() {
    ChatResponse resp = ChatResponse.withAction("done", "session-2", "rca_complete");

    assertThat(resp.message()).isEqualTo("done");
    assertThat(resp.sessionId()).isEqualTo("session-2");
    assertThat(resp.action()).isEqualTo("rca_complete");
    assertThat(resp.rca()).isNull();
  }

  @Test
  void rcaCard_carriesSuspectCommitsWithTheirReasons() {
    Instant now = Instant.parse("2026-12-13T09:00:00Z");
    SuspectCommit suspect =
        new SuspectCommit(
            "abcd1234",
            "Dana",
            "Refactor login",
            now,
            List.of("last changed the lines around UserService.java:42"));
    RcaResponse response =
        new RcaResponse("Null user", "HIGH", List.of(), List.of(), List.of(), List.of(), now)
            .withSuspectCommits(List.of(suspect));

    ChatResponse.RcaCard card = ChatResponse.RcaCard.from(response);

    assertThat(card.suspects()).hasSize(1);
    ChatResponse.RcaCard.SuspectRef ref = card.suspects().get(0);
    assertThat(ref.commitId()).isEqualTo("abcd1234");
    assertThat(ref.author()).isEqualTo("Dana");
    assertThat(ref.message()).isEqualTo("Refactor login");
    assertThat(ref.reasons()).containsExactly("last changed the lines around UserService.java:42");

    RcaResponse none = new RcaResponse("x", "LOW", List.of(), List.of(), List.of(), List.of(), now);
    assertThat(ChatResponse.RcaCard.from(none).suspects()).isEmpty();
  }

  @Test
  void chatRequest_recordAccessors() {
    ChatRequest req = new ChatRequest("test message", "session-abc");

    assertThat(req.message()).isEqualTo("test message");
    assertThat(req.sessionId()).isEqualTo("session-abc");
  }

  @Test
  void chatRequest_nullSessionId() {
    ChatRequest req = new ChatRequest("hello", null);

    assertThat(req.sessionId()).isNull();
  }
}
