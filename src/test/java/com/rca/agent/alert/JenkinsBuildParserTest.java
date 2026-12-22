package com.rca.agent.alert;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rca.agent.analyzer.git.TimeWindowParser;
import com.rca.agent.analyzer.log.PlainTextLogParser;
import java.time.Instant;
import java.util.List;
import java.util.regex.Matcher;
import org.junit.jupiter.api.Test;

class JenkinsBuildParserTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");

  /** A Notification plugin delivery for a failed build, with three console lines. */
  static String payload(String phase, String status) {
    return """
        {
          "name": "shop",
          "display_name": "shop",
          "url": "job/shop/",
          "build": {
            "full_url": "https://jenkins.example.com/job/shop/42/",
            "number": 42,
            "queue_id": 7,
            "timestamp": 1797933600000,
            "duration": 600000,
            "phase": "%s",
            "status": "%s",
            "url": "job/shop/42/",
            "scm": {
              "url": "https://github.com/acme/shop.git",
              "branch": "origin/main",
              "commit": "c6d86dc7a1b2c3d4e5f60718293a4b5c6d7e8f90"
            },
            "log": "[INFO] Building shop\\n[ERROR] Tests failed: 1\\n\\n[ERROR] OrderTest:42"
          }
        }
        """
        .formatted(phase, status);
  }

  private static JsonNode json(String s) throws Exception {
    return MAPPER.readTree(s);
  }

  @Test
  void failedBuild_becomesOneAlert() throws Exception {
    AlertEvent event =
        JenkinsBuildParser.parse(json(payload("FINALIZED", "FAILURE")), null, null, NOW)
            .orElseThrow();

    assertThat(event.source()).isEqualTo("jenkins");
    assertThat(event.issueDescription())
        .isEqualTo("Jenkins build shop #42 failed on branch main (commit c6d86dc7)");
    assertThat(event.logContent())
        .isEqualTo(
            "2026-12-22T10:00:00Z ERROR [Jenkins shop #42] Build FAILURE on main at c6d86dc7\n"
                + "[INFO] Building shop\n"
                + "[ERROR] Tests failed: 1\n"
                + "[ERROR] OrderTest:42");
    assertThat(event.repo()).isEqualTo("https://github.com/acme/shop.git");
    assertThat(event.branch()).isEqualTo("main");
    assertThat(event.link()).isEqualTo("https://jenkins.example.com/job/shop/42/");
    assertThat(event.workflowRun()).isNull();
    assertThat(event.fingerprint())
        .isEqualTo("jenkins|job/shop/|c6d86dc7a1b2c3d4e5f60718293a4b5c6d7e8f90");

    var range = TimeWindowParser.parse(event.timeWindow());
    assertThat(range.start()).isEqualTo(Instant.parse("2026-12-21T10:00:00Z"));
    assertThat(range.end()).isEqualTo(Instant.parse("2026-12-22T10:10:00Z"));
  }

  @Test
  void completedAndFinalizedNotices_shareAFingerprint() throws Exception {
    AlertEvent completed =
        JenkinsBuildParser.parse(json(payload("COMPLETED", "FAILURE")), null, null, NOW)
            .orElseThrow();
    AlertEvent finalized =
        JenkinsBuildParser.parse(json(payload("FINALIZED", "FAILURE")), null, null, NOW)
            .orElseThrow();

    assertThat(completed.fingerprint()).isEqualTo(finalized.fingerprint());
  }

  @Test
  void unstableBuild_isAWarning() throws Exception {
    AlertEvent event =
        JenkinsBuildParser.parse(json(payload("COMPLETED", "UNSTABLE")), null, null, NOW)
            .orElseThrow();

    assertThat(event.issueDescription()).startsWith("Jenkins build shop #42 is unstable");
    assertThat(event.logContent()).startsWith("2026-12-22T10:00:00Z WARN [Jenkins shop #42]");
  }

  @Test
  void otherStatusesAndPhases_areNotAnalyzed() throws Exception {
    for (String status : List.of("SUCCESS", "ABORTED", "NOT_BUILT", "")) {
      assertThat(JenkinsBuildParser.parse(json(payload("FINALIZED", status)), null, null, NOW))
          .isEmpty();
    }
    for (String phase : List.of("QUEUED", "STARTED", "")) {
      assertThat(JenkinsBuildParser.parse(json(payload(phase, "FAILURE")), null, null, NOW))
          .isEmpty();
    }
    assertThat(JenkinsBuildParser.parse(json("{}"), null, null, NOW)).isEmpty();
  }

  @Test
  void firstLogLine_isUnderstoodByTheLogParser() throws Exception {
    AlertEvent event =
        JenkinsBuildParser.parse(json(payload("FINALIZED", "FAILURE")), null, null, NOW)
            .orElseThrow();
    var entries = new PlainTextLogParser().parse(event.logContent());

    assertThat(entries).isNotEmpty();
    assertThat(entries.get(0).level()).isEqualTo("ERROR");
    assertThat(entries.get(0).timestamp()).isEqualTo(Instant.parse("2026-12-22T10:00:00Z"));
  }

  @Test
  void repoOverrideAndFallback() throws Exception {
    String failed = payload("FINALIZED", "FAILURE");
    String sshRepo = failed.replace("https://github.com/acme/shop.git", "git@github.com:acme/shop");
    String fallback = "https://git.example.com/shop";
    String mirror = "https://git.example.com/mirror";

    AlertEvent fromSsh = JenkinsBuildParser.parse(json(sshRepo), null, fallback, NOW).orElseThrow();
    AlertEvent overridden =
        JenkinsBuildParser.parse(json(failed), mirror, fallback, NOW).orElseThrow();

    assertThat(fromSsh.repo()).isEqualTo(fallback);
    assertThat(overridden.repo()).isEqualTo(mirror);
  }

  @Test
  void branchNames_loseTheirRemotePrefix() {
    assertThat(JenkinsBuildParser.branch("origin/main")).isEqualTo("main");
    assertThat(JenkinsBuildParser.branch("refs/heads/feature/retry")).isEqualTo("feature/retry");
    assertThat(JenkinsBuildParser.branch("refs/remotes/origin/release-1.2"))
        .isEqualTo("release-1.2");
    assertThat(JenkinsBuildParser.branch("*/develop")).isEqualTo("develop");
    assertThat(JenkinsBuildParser.branch("main")).isEqualTo("main");
    assertThat(JenkinsBuildParser.branch("")).isNull();
    assertThat(JenkinsBuildParser.branch("bad branch; rm -rf")).isNull();
    assertThat(JenkinsBuildParser.branch("../../etc")).isNull();
  }

  @Test
  void minimalBuild_stillGivesAnAlert() throws Exception {
    String minimal = "{\"build\":{\"phase\":\"FINALIZED\",\"status\":\"FAILURE\"}}";
    AlertEvent event = JenkinsBuildParser.parse(json(minimal), null, null, NOW).orElseThrow();

    assertThat(event.issueDescription()).isEqualTo("Jenkins build job failed");
    assertThat(event.logContent())
        .isEqualTo("2026-12-22T12:00:00Z ERROR [Jenkins job] Build FAILURE");
    assertThat(event.timeWindow()).isNull();
    assertThat(event.link()).isNull();
    assertThat(event.branch()).isNull();
    assertThat(event.fingerprint()).isNull();
  }

  @Test
  void withoutACommit_theBuildNumberMarksRepeats() throws Exception {
    String noCommit =
        payload("FINALIZED", "FAILURE")
            .replace("c6d86dc7a1b2c3d4e5f60718293a4b5c6d7e8f90", "not a sha");
    AlertEvent event = JenkinsBuildParser.parse(json(noCommit), null, null, NOW).orElseThrow();

    assertThat(event.fingerprint()).isEqualTo("jenkins|job/shop/|#42");
    assertThat(event.issueDescription()).doesNotContain("commit");
  }

  @Test
  void jobNameWithLineBreaks_cannotAddLogLines() throws Exception {
    String forged =
        payload("FINALIZED", "FAILURE")
            .replace("\"name\": \"shop\"", "\"name\": \"shop\\n2026-12-22T00:00:00Z ERROR forged\"")
            .replace("\"log\":", "\"ignored\":");
    AlertEvent event = JenkinsBuildParser.parse(json(forged), null, null, NOW).orElseThrow();

    assertThat(event.logContent()).doesNotContain("\n");
    assertThat(event.logContent()).contains("[Jenkins shop 2026-12-22T00:00:00Z ERROR forged #42]");
  }

  @Test
  void longConsole_keepsTheLastLines() throws Exception {
    StringBuilder lines = new StringBuilder();
    for (int i = 1; i <= JenkinsBuildParser.MAX_LOG_LINES + 5; i++) {
      lines.append("line ").append(i).append("\\n");
    }
    String log = Matcher.quoteReplacement("\"log\": \"" + lines + "\"");
    String body = payload("FINALIZED", "FAILURE").replaceFirst("\"log\": \".*\"", log);
    AlertEvent event = JenkinsBuildParser.parse(json(body), null, null, NOW).orElseThrow();

    List<String> logLines = event.logContent().lines().toList();
    assertThat(logLines.get(1)).isEqualTo("WARN 5 earlier console lines not shown");
    assertThat(logLines.get(2)).isEqualTo("line 6");
    assertThat(logLines.get(logLines.size() - 1))
        .isEqualTo("line " + (JenkinsBuildParser.MAX_LOG_LINES + 5));
    assertThat(logLines).hasSize(JenkinsBuildParser.MAX_LOG_LINES + 2);
  }

  @Test
  void logAsAnArray_works() throws Exception {
    String body =
        payload("FINALIZED", "FAILURE")
            .replaceFirst("\"log\": \".*\"", "\"log\": [\"first\", \"second\"]");
    AlertEvent event = JenkinsBuildParser.parse(json(body), null, null, NOW).orElseThrow();

    assertThat(event.logContent()).endsWith("\nfirst\nsecond");
  }
}
