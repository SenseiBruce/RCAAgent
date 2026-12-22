package com.rca.agent.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PromptBudgetTest {

  private static final String TEMPLATE =
      "Issue:\n{{issueDescription}}\n\n{{logSummary}}\n\n{{codeContext}}\n\n{{gitSummary}}\n";

  private static Map<String, String> sections(String logs, String code, String git) {
    Map<String, String> values = new LinkedHashMap<>();
    values.put("issueDescription", "Checkout fails with NullPointerException");
    values.put("logSummary", logs);
    values.put("codeContext", code);
    values.put("gitSummary", git);
    return values;
  }

  private static String render(Map<String, String> values) {
    String out = TEMPLATE;
    for (Map.Entry<String, String> e : values.entrySet()) {
      out = out.replace("{{" + e.getKey() + "}}", e.getValue());
    }
    return out;
  }

  private static String lines(String prefix, int count) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < count; i++) sb.append(prefix).append(' ').append(i).append('\n');
    return sb.toString();
  }

  @Test
  void leavesAPromptUnderTheLimitAsItIs() {
    Map<String, String> values = sections("ERROR one\n", "code\n", "commit abc\n");

    PromptBudget.Result result = PromptBudget.fit(TEMPLATE, values, 10_000, Set.of());

    assertThat(result.wasCut()).isFalse();
    assertThat(result.variables()).isEqualTo(values);
  }

  @Test
  void zeroMeansNoLimit() {
    Map<String, String> values = sections(lines("ERROR", 5_000), "code\n", "commit\n");

    PromptBudget.Result result = PromptBudget.fit(TEMPLATE, values, 0, Set.of());

    assertThat(result.wasCut()).isFalse();
    assertThat(result.variables()).isEqualTo(values);
  }

  @Test
  void cutsOnlyTheLongestSectionAndFitsTheLimit() {
    String logs = lines("ERROR request failed", 5_000);
    Map<String, String> values = sections(logs, "int total = cart.total();\n", "commit abc\n");

    PromptBudget.Result result =
        PromptBudget.fit(TEMPLATE, values, 20_000, Set.of("issueDescription"));

    assertThat(render(result.variables()).length()).isLessThanOrEqualTo(20_000);
    assertThat(result.cutSections()).containsOnlyKeys("logSummary");
    assertThat(result.variables().get("codeContext")).isEqualTo(values.get("codeContext"));
    assertThat(result.variables().get("gitSummary")).isEqualTo(values.get("gitSummary"));
    String cutLogs = result.variables().get("logSummary");
    assertThat(cutLogs)
        .startsWith("ERROR request failed 0\n")
        .endsWith("ERROR request failed 4999\n")
        .contains("characters left out to fit the prompt size limit");
    assertThat(cutLogs.length() + result.cutSections().get("logSummary"))
        .isGreaterThan(logs.length());
  }

  @Test
  void keepsWholeLinesAroundTheCut() {
    String logs = lines("WARN slow query on orders table", 2_000);

    String cut = PromptBudget.shorten(logs, 3_000);

    assertThat(cut.length()).isLessThanOrEqualTo(3_000);
    String[] parts = cut.split("\n\\[\\.\\.\\. \\d+ characters left out[^\n]*\n");
    assertThat(parts).hasSize(2);
    assertThat(parts[0]).endsWith("\n");
    assertThat(parts[1]).startsWith("WARN slow query on orders table ");
  }

  @Test
  void sharesTheRoomBetweenSeveralLongSections() {
    Map<String, String> values =
        sections(lines("ERROR", 4_000), lines("code", 4_000), lines("commit", 4_000));

    PromptBudget.Result result =
        PromptBudget.fit(TEMPLATE, values, 9_000, Set.of("issueDescription"));

    assertThat(render(result.variables()).length()).isLessThanOrEqualTo(9_000);
    assertThat(result.cutSections()).containsOnlyKeys("logSummary", "codeContext", "gitSummary");
    for (String name : result.cutSections().keySet()) {
      assertThat(result.variables().get(name).length()).isBetween(2_000, 3_000);
    }
  }

  @Test
  void neverCutsTheIssueDescription() {
    Map<String, String> values = sections(lines("ERROR", 3_000), "", "");
    values.put("issueDescription", "x".repeat(5_000));

    PromptBudget.Result result =
        PromptBudget.fit(TEMPLATE, values, 6_000, Set.of("issueDescription"));

    assertThat(result.variables().get("issueDescription")).hasSize(5_000);
    assertThat(result.cutSections()).containsOnlyKeys("logSummary");
  }

  @Test
  void ignoresValuesTheTemplateDoesNotUse() {
    Map<String, String> values = sections("ERROR\n", "code\n", "commit\n");
    values.put("pastIncidents", "y".repeat(50_000));

    PromptBudget.Result result = PromptBudget.fit(TEMPLATE, values, 1_000, Set.of());

    assertThat(result.wasCut()).isFalse();
  }
}
