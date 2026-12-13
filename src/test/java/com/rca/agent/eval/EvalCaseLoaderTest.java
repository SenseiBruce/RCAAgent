package com.rca.agent.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rca.agent.analyzer.log.JsonLogParser;
import com.rca.agent.analyzer.log.LogAnalyzerService;
import com.rca.agent.analyzer.log.PlainTextLogParser;
import com.rca.agent.config.RcaProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EvalCaseLoaderTest {

  private final EvalCaseLoader loader = new EvalCaseLoader();

  @Test
  void bundledSet_loadsEveryFileWithUniqueIds() throws IOException {
    List<EvalCase> cases = loader.load(null);

    long files;
    try (var stream = Files.list(Path.of("src/main/resources/eval/incidents"))) {
      files = stream.filter(p -> p.toString().endsWith(".json")).count();
    }
    assertThat(cases).hasSize((int) files).hasSizeGreaterThanOrEqualTo(10);
    Set<String> ids = new HashSet<>();
    cases.forEach(c -> assertThat(ids.add(c.id())).as("unique id %s", c.id()).isTrue());
  }

  @Test
  void bundledSet_everyCaseHasLogsWithErrorsAndExpectations() {
    LogAnalyzerService logAnalyzer =
        new LogAnalyzerService(
            List.of(new JsonLogParser(), new PlainTextLogParser()), new RcaProperties());
    for (EvalCase c : loader.load(null)) {
      assertThat(c.title()).as(c.id()).isNotBlank();
      assertThat(c.expected().rootCauseKeywords()).as(c.id()).isNotEmpty();
      assertThat(c.expected().severities()).as(c.id()).isNotEmpty();
      assertThat(logAnalyzer.analyze(c.logContent())).as(c.id()).isNotEmpty();
    }
  }

  @Test
  void extraDir_addsCasesAndSkipsBadOrDuplicateOnes(@TempDir Path dir) throws IOException {
    Files.writeString(
        dir.resolve("a-extra.json"),
        """
        {"id":"extra-case","title":"Extra","issueDescription":"Something broke",
         "logContent":"x","expected":{"rootCauseKeywords":["broke"]},"notes":"ignored"}
        """);
    Files.writeString(
        dir.resolve("b-dup.json"),
        """
        {"id":"db-pool-exhausted","title":"Dup","issueDescription":"d",
         "expected":{"rootCauseKeywords":["x"]}}
        """);
    Files.writeString(dir.resolve("c-bad.json"), "{ not json");
    Files.writeString(dir.resolve("notes.txt"), "not a case");

    List<EvalCase> cases = loader.load(dir.toString());
    List<EvalCase> bundled = loader.load(null);

    assertThat(cases).hasSize(bundled.size() + 1);
    assertThat(cases.get(cases.size() - 1).id()).isEqualTo("extra-case");
    assertThat(cases.get(cases.size() - 1).expected().minRecommendations()).isEqualTo(1);
  }

  @Test
  void missingDir_isIgnored(@TempDir Path dir) {
    assertThat(loader.load(dir.resolve("nope").toString())).hasSize(loader.load("").size());
  }

  @Test
  void validate_rejectsBadCases() {
    EvalCase.Expectation ok = new EvalCase.Expectation(null, List.of("x"), null);
    assertThatThrownBy(() -> EvalCaseLoader.validate(new EvalCase("Bad Id", "t", "d", null, ok)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> EvalCaseLoader.validate(new EvalCase("ok", "t", " ", null, ok)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> EvalCaseLoader.validate(new EvalCase("ok", "t", "d", null, null)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                EvalCaseLoader.validate(
                    new EvalCase("ok", "t", "d", null, new EvalCase.Expectation(null, null, null))))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
