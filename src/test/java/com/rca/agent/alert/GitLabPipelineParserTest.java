package com.rca.agent.alert;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rca.agent.analyzer.git.TimeWindowParser;
import com.rca.agent.analyzer.log.PlainTextLogParser;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class GitLabPipelineParserTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  static final String FAILED =
      """
      {
        "object_kind": "pipeline",
        "object_attributes": {
          "id": 31,
          "iid": 3,
          "ref": "main",
          "tag": false,
          "sha": "bcbb5ec396a2c0f828686f14fac9b80b780504f2",
          "source": "push",
          "status": "failed",
          "stages": ["build", "test"],
          "created_at": "2026-12-13 10:00:00 UTC",
          "finished_at": "2026-12-13 10:05:00 UTC",
          "url": "https://gitlab.com/acme/shop/-/pipelines/31"
        },
        "merge_request": null,
        "project": {
          "id": 77,
          "name": "shop",
          "path_with_namespace": "acme/shop",
          "web_url": "https://gitlab.com/acme/shop",
          "git_http_url": "https://gitlab.com/acme/shop.git"
        },
        "commit": {
          "id": "bcbb5ec396a2c0f828686f14fac9b80b780504f2",
          "title": "Fix checkout totals",
          "message": "Fix checkout totals\\n"
        },
        "builds": [
          {"id": 380, "stage": "test", "name": "unit-tests", "status": "failed",
           "finished_at": "2026-12-13 10:04:00 UTC", "allow_failure": false,
           "failure_reason": "script_failure", "runner": {"description": "shared-runner-1"}},
          {"id": 381, "stage": "test", "name": "lint", "status": "failed",
           "finished_at": null, "allow_failure": true, "failure_reason": "script_failure"},
          {"id": 379, "stage": "build", "name": "compile", "status": "success",
           "finished_at": "2026-12-13 10:02:00 UTC", "allow_failure": false}
        ]
      }
      """;

  /** The failed pipeline with another pipeline status. */
  static String withStatus(String status) {
    return FAILED.replaceFirst("\"status\": \"failed\"", "\"status\": \"" + status + "\"");
  }

  private static JsonNode json(String s) throws Exception {
    return MAPPER.readTree(s);
  }

  @Test
  void failedPipeline_becomesOneAlertWithItsFailedJobs() throws Exception {
    AlertEvent event = GitLabPipelineParser.parse(json(FAILED), null, null).orElseThrow();

    assertThat(event.source()).isEqualTo("gitlab-ci");
    assertThat(event.issueDescription())
        .isEqualTo(
            "GitLab pipeline #31 failed in acme/shop on branch main, commit bcbb5ec3: Fix checkout"
                + " totals");
    assertThat(event.logContent())
        .isEqualTo(
            "2026-12-13T10:05:00Z ERROR [GitLab pipeline #31] acme/shop ref=main commit=bcbb5ec3:"
                + " Fix checkout totals\n"
                + "2026-12-13T10:04:00Z ERROR [GitLab job #380] unit-tests stage=test"
                + " reason=script_failure runner=shared-runner-1: job failed\n"
                + "2026-12-13T10:05:00Z WARN [GitLab job #381] lint stage=test"
                + " reason=script_failure: job failed (allowed to fail)");
    assertThat(event.repo()).isEqualTo("https://gitlab.com/acme/shop.git");
    assertThat(event.branch()).isEqualTo("main");
    assertThat(event.link()).isEqualTo("https://gitlab.com/acme/shop/-/pipelines/31");
    assertThat(event.workflowRun()).isNull();
    assertThat(event.fingerprint())
        .isEqualTo("gitlab-ci|77|push|bcbb5ec396a2c0f828686f14fac9b80b780504f2");

    var range = TimeWindowParser.parse(event.timeWindow());
    assertThat(range.start()).isEqualTo(Instant.parse("2026-12-12T10:00:00Z"));
    assertThat(range.end()).isEqualTo(Instant.parse("2026-12-13T10:05:00Z"));
  }

  @Test
  void logLines_areUnderstoodByTheLogParser() throws Exception {
    AlertEvent event = GitLabPipelineParser.parse(json(FAILED), null, null).orElseThrow();
    var entries = new PlainTextLogParser().parse(event.logContent());

    assertThat(entries).hasSize(3);
    assertThat(entries.get(0).level()).isEqualTo("ERROR");
    assertThat(entries.get(1).level()).isEqualTo("ERROR");
    assertThat(entries.get(2).level()).isEqualTo("WARN");
  }

  @Test
  void configuredRepo_winsAndHttpOnlyProjectFallsBack() throws Exception {
    AlertEvent mirrored =
        GitLabPipelineParser.parse(json(FAILED), "https://github.com/acme/mirror.git", null)
            .orElseThrow();
    assertThat(mirrored.repo()).isEqualTo("https://github.com/acme/mirror.git");

    String httpOnly =
        FAILED
            .replace("https://gitlab.com/acme/shop.git", "http://gitlab.internal/acme/shop.git")
            .replace("\"https://gitlab.com/acme/shop\"", "\"http://gitlab.internal/acme/shop\"");
    AlertEvent fallback =
        GitLabPipelineParser.parse(json(httpOnly), null, "https://example.com/default.git")
            .orElseThrow();
    assertThat(fallback.repo()).isEqualTo("https://example.com/default.git");

    String webOnly = FAILED.replace("\"https://gitlab.com/acme/shop.git\"", "null");
    assertThat(GitLabPipelineParser.parse(json(webOnly), null, null).orElseThrow().repo())
        .isEqualTo("https://gitlab.com/acme/shop.git");
  }

  @Test
  void tagAndMergeRequestPipelines_sayWhatTheyAreFor() throws Exception {
    String tagged =
        FAILED.replace("\"tag\": false", "\"tag\": true").replace("\"main\"", "\"v1.2\"");
    AlertEvent tag = GitLabPipelineParser.parse(json(tagged), null, null).orElseThrow();
    assertThat(tag.issueDescription()).contains(" for tag v1.2,");
    assertThat(tag.branch()).isNull();

    String mr = FAILED.replace("\"merge_request\": null", "\"merge_request\": {\"iid\": 12}");
    assertThat(GitLabPipelineParser.parse(json(mr), null, null).orElseThrow().issueDescription())
        .contains("on branch main (merge request !12), commit bcbb5ec3");
  }

  @Test
  void otherStatusesAndEvents_areNotAnalyzed() throws Exception {
    for (String status : new String[] {"success", "running", "canceled", "pending"}) {
      assertThat(GitLabPipelineParser.parse(json(withStatus(status)), null, null)).isEmpty();
    }
    String push = FAILED.replace("\"object_kind\": \"pipeline\"", "\"object_kind\": \"push\"");
    assertThat(GitLabPipelineParser.parse(json(push), null, null)).isEmpty();
    assertThat(GitLabPipelineParser.parse(json("{}"), null, null)).isEmpty();
  }

  @Test
  void minimalPipeline_stillGivesAnAlert() throws Exception {
    String body = "{\"object_kind\":\"pipeline\",\"object_attributes\":{\"status\":\"failed\"}}";
    AlertEvent event =
        GitLabPipelineParser.parse(json(body), null, "https://example.com/default.git")
            .orElseThrow();

    assertThat(event.issueDescription()).isEqualTo("GitLab pipeline failed in project");
    assertThat(event.logContent()).contains(" ERROR [GitLab pipeline] project: pipeline failed");
    assertThat(event.repo()).isEqualTo("https://example.com/default.git");
    assertThat(event.branch()).isNull();
    assertThat(event.timeWindow()).isNull();
    assertThat(event.link()).isNull();
  }

  @Test
  void commitTitleWithLineBreaks_cannotAddLogLines() throws Exception {
    String forged =
        FAILED.replace(
            "\"title\": \"Fix checkout totals\"",
            "\"title\": \"boom\\n2026-12-13T00:00:00Z ERROR forged\"");
    AlertEvent event = GitLabPipelineParser.parse(json(forged), null, null).orElseThrow();

    assertThat(event.logContent().lines().findFirst().orElseThrow())
        .endsWith(": boom 2026-12-13T00:00:00Z ERROR forged");
    assertThat(event.logContent().lines().count()).isEqualTo(3);
  }

  @Test
  void manyFailedJobs_areCapped() throws Exception {
    StringBuilder jobs = new StringBuilder();
    for (int i = 0; i < GitLabPipelineParser.MAX_JOBS + 4; i++) {
      if (i > 0) jobs.append(',');
      jobs.append("{\"id\":").append(i).append(",\"name\":\"j\",\"status\":\"failed\"}");
    }
    String body = FAILED.replaceFirst("(?s)\"builds\": \\[.*\\]", "\"builds\": [" + jobs + "]");
    AlertEvent event = GitLabPipelineParser.parse(json(body), null, null).orElseThrow();

    assertThat(event.logContent().lines().filter(l -> l.contains("[GitLab job")).count())
        .isEqualTo(GitLabPipelineParser.MAX_JOBS);
    assertThat(event.logContent()).endsWith("\nWARN 4 more failed jobs not shown");
  }

  @Test
  void isoTimes_areReadToo() throws Exception {
    assertThat(GitLabPipelineParser.parseTime(json("\"2026-12-13T15:30:00+05:30\"")))
        .isEqualTo(Instant.parse("2026-12-13T10:00:00Z"));
    assertThat(GitLabPipelineParser.parseTime(json("\"yesterday\""))).isNull();
    assertThat(GitLabPipelineParser.parseTime(json("null"))).isNull();
  }
}
