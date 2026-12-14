package com.rca.agent.alert;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rca.agent.analyzer.git.TimeWindowParser;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class GitHubWorkflowRunParserTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  static String payload(String action, String conclusion) {
    return """
        {
          "action": "%s",
          "workflow_run": {
            "id": 123456789,
            "name": "CI",
            "run_number": 42,
            "head_branch": "feature/login",
            "head_sha": "0123456789abcdef0123",
            "display_title": "Add login retry",
            "conclusion": "%s",
            "html_url": "https://github.com/acme/shop/actions/runs/123456789",
            "run_started_at": "2026-12-13T09:50:00Z",
            "updated_at": "2026-12-13T10:00:00Z"
          },
          "repository": {
            "full_name": "acme/shop",
            "clone_url": "https://github.com/acme/shop.git"
          }
        }
        """
        .formatted(action, conclusion);
  }

  private static JsonNode json(String s) throws Exception {
    return MAPPER.readTree(s);
  }

  @Test
  void failedRun_becomesAlert() throws Exception {
    AlertEvent event =
        GitHubWorkflowRunParser.parse(json(payload("completed", "failure"))).orElseThrow();

    assertThat(event.source()).isEqualTo("github-actions");
    assertThat(event.issueDescription())
        .isEqualTo(
            "GitHub Actions workflow 'CI' failure in acme/shop on branch feature/login"
                + " (run #42, commit 01234567): Add login retry");
    assertThat(event.repo()).isEqualTo("https://github.com/acme/shop.git");
    assertThat(event.branch()).isEqualTo("feature/login");
    assertThat(event.link()).isEqualTo("https://github.com/acme/shop/actions/runs/123456789");
    assertThat(event.workflowRun()).isEqualTo(new AlertEvent.WorkflowRun("acme/shop", 123456789L));
    assertThat(event.logContent()).isNull();
    assertThat(event.fingerprint()).isEqualTo("github-actions|acme/shop|CI|0123456789abcdef0123");

    var range = TimeWindowParser.parse(event.timeWindow());
    assertThat(range.start()).isEqualTo(Instant.parse("2026-12-12T09:50:00Z"));
    assertThat(range.end()).isEqualTo(Instant.parse("2026-12-13T10:00:00Z"));
  }

  @Test
  void timedOutRun_isAlertWithReadableConclusion() throws Exception {
    AlertEvent event =
        GitHubWorkflowRunParser.parse(json(payload("completed", "timed_out"))).orElseThrow();
    assertThat(event.issueDescription()).contains("'CI' timed out in acme/shop");
  }

  @Test
  void successfulOrUnfinishedRuns_areIgnored() throws Exception {
    assertThat(GitHubWorkflowRunParser.parse(json(payload("completed", "success")))).isEmpty();
    assertThat(GitHubWorkflowRunParser.parse(json(payload("completed", "cancelled")))).isEmpty();
    assertThat(GitHubWorkflowRunParser.parse(json(payload("requested", "failure")))).isEmpty();
  }

  @Test
  void unsafeRepositoryFields_areIgnored() throws Exception {
    String badName = payload("completed", "failure").replace("acme/shop\"", "acme/../shop?x\"");
    assertThat(GitHubWorkflowRunParser.parse(json(badName))).isEmpty();

    String badUrl =
        payload("completed", "failure")
            .replace("https://github.com/acme/shop.git", "file:///etc/passwd");
    assertThat(GitHubWorkflowRunParser.parse(json(badUrl))).isEmpty();
  }

  @Test
  void missingOptionalFields_stillParse() throws Exception {
    String minimal =
        """
        {"action":"completed",
         "workflow_run":{"id":7,"conclusion":"failure","updated_at":"not a date"},
         "repository":{"full_name":"a/b","clone_url":"https://github.com/a/b.git"}}
        """;
    AlertEvent event = GitHubWorkflowRunParser.parse(json(minimal)).orElseThrow();
    assertThat(event.issueDescription())
        .isEqualTo("GitHub Actions workflow 'workflow' failure in a/b (run #7)");
    assertThat(event.branch()).isNull();
    assertThat(event.link()).isNull();
    assertThat(event.timeWindow()).isNull();
    assertThat(event.fingerprint()).isEqualTo("github-actions|a/b|workflow|run:7");
  }

  @Test
  void forkPullRequest_readsCodeFromHeadRepository() throws Exception {
    String fork =
        payload("completed", "failure")
            .replace(
                "\"updated_at\": \"2026-12-13T10:00:00Z\"",
                "\"updated_at\": \"2026-12-13T10:00:00Z\","
                    + " \"head_repository\": {\"full_name\": \"dev/shop\","
                    + " \"html_url\": \"https://github.com/dev/shop\"}");

    AlertEvent event = GitHubWorkflowRunParser.parse(json(fork)).orElseThrow();

    assertThat(event.repo()).isEqualTo("https://github.com/dev/shop.git");
    assertThat(event.branch()).isEqualTo("feature/login");
    assertThat(event.workflowRun()).isEqualTo(new AlertEvent.WorkflowRun("acme/shop", 123456789L));
  }

  @Test
  void headRepository_cloneUrlWinsAndSameRepoOrUnsafeFallsBackToBase() throws Exception {
    String withClone =
        payload("completed", "failure")
            .replace(
                "\"updated_at\": \"2026-12-13T10:00:00Z\"",
                "\"updated_at\": \"2026-12-13T10:00:00Z\","
                    + " \"head_repository\": {\"full_name\": \"dev/shop\","
                    + " \"clone_url\": \"https://github.com/dev/shop-clone.git\"}");
    assertThat(GitHubWorkflowRunParser.parse(json(withClone)).orElseThrow().repo())
        .isEqualTo("https://github.com/dev/shop-clone.git");

    String same = withClone.replace("\"full_name\": \"dev/shop\"", "\"full_name\": \"ACME/shop\"");
    assertThat(GitHubWorkflowRunParser.parse(json(same)).orElseThrow().repo())
        .isEqualTo("https://github.com/acme/shop.git");

    String unsafe =
        withClone.replace(
            "\"clone_url\": \"https://github.com/dev/shop-clone.git\"",
            "\"clone_url\": \"git@github.com:dev/shop.git\","
                + " \"html_url\": \"https://evil.example/other\"");
    assertThat(GitHubWorkflowRunParser.parse(json(unsafe)).orElseThrow().repo())
        .isEqualTo("https://github.com/acme/shop.git");
  }
}
