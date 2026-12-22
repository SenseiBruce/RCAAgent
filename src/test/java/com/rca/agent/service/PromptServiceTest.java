package com.rca.agent.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.rca.agent.config.RcaProperties;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PromptServiceTest {

  private static Map<String, String> variables(String logs) {
    return Map.of(
        "issueDescription", "Orders API returns 500",
        "logSummary", logs,
        "codeContext", "SOURCE CODE CONTEXT:\nOrderService.java:42\n",
        "gitSummary", "RECENT COMMITS:\nabc12345 Fix totals\n",
        "pastIncidents", "");
  }

  private static String hugeLogs() {
    StringBuilder sb = new StringBuilder("LOG SUMMARY:\n");
    for (int i = 0; i < 20_000; i++) {
      sb.append("ERROR OrderService - timeout calling payments, attempt ").append(i).append('\n');
    }
    return sb.toString();
  }

  @Test
  void keepsThePromptUnderTheConfiguredLimit() {
    RcaProperties properties = new RcaProperties();
    properties.getLlm().setPromptMaxChars(30_000);

    String prompt = new PromptService(properties).renderRcaPrompt(variables(hugeLogs()));

    assertThat(prompt.length()).isLessThanOrEqualTo(30_000);
    assertThat(prompt)
        .contains("Orders API returns 500")
        .contains("OrderService.java:42")
        .contains("abc12345 Fix totals")
        .contains("characters left out to fit the prompt size limit")
        .contains("attempt 0\n")
        .contains("attempt 19999\n")
        .contains("\"rootCause\"");
  }

  @Test
  void hasALimitByDefault() {
    assertThat(new RcaProperties().getLlm().getPromptMaxChars()).isEqualTo(100_000);
  }

  @Test
  void noLimitSendsEverything() {
    RcaProperties properties = new RcaProperties();
    properties.getLlm().setPromptMaxChars(0);
    String logs = hugeLogs();

    String prompt = new PromptService(properties).renderRcaPrompt(variables(logs));

    assertThat(prompt).contains(logs).doesNotContain("left out to fit");
  }

  @Test
  void aSmallPromptIsNotChanged() {
    String prompt = new PromptService(100_000).renderRcaPrompt(variables("LOG SUMMARY:\nok\n"));

    assertThat(prompt).contains("LOG SUMMARY:\nok\n").doesNotContain("left out to fit");
  }
}
