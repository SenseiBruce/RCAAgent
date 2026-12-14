package com.rca.agent.alert;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Turns a GitHub {@code workflow_run} webhook into an {@link AlertEvent}. Only completed runs that
 * failed or timed out produce an event.
 */
public final class GitHubWorkflowRunParser {

  static final String SOURCE = "github-actions";
  private static final Set<String> FAILED = Set.of("failure", "timed_out", "startup_failure");
  private static final Pattern FULL_NAME = Pattern.compile("^[\\w.-]+/[\\w.-]+$");
  private static final Duration LOOKBACK = Duration.ofHours(24);

  private GitHubWorkflowRunParser() {}

  /**
   * Parses a {@code workflow_run} payload.
   *
   * @param payload the webhook JSON
   * @return the alert, or empty when the run did not fail or the payload is incomplete
   */
  public static Optional<AlertEvent> parse(JsonNode payload) {
    if (!"completed".equals(payload.path("action").asText())) return Optional.empty();
    JsonNode run = payload.path("workflow_run");
    if (!FAILED.contains(run.path("conclusion").asText())) return Optional.empty();

    String fullName = payload.path("repository").path("full_name").asText("");
    String cloneUrl = payload.path("repository").path("clone_url").asText("");
    long runId = run.path("id").asLong(0);
    if (!FULL_NAME.matcher(fullName).matches() || !cloneUrl.startsWith("https://") || runId <= 0) {
      return Optional.empty();
    }

    String workflow = run.path("name").asText("workflow");
    String branch = blankToNull(run.path("head_branch").asText(null));
    String sha = run.path("head_sha").asText("");
    String shortSha = sha.length() > 8 ? sha.substring(0, 8) : sha;
    String title = run.path("display_title").asText("");

    StringBuilder description =
        new StringBuilder("GitHub Actions workflow '")
            .append(workflow)
            .append("' ")
            .append(run.path("conclusion").asText().replace('_', ' '))
            .append(" in ")
            .append(fullName);
    if (branch != null) description.append(" on branch ").append(branch);
    description.append(" (run #").append(run.path("run_number").asLong(runId));
    if (!shortSha.isEmpty()) description.append(", commit ").append(shortSha);
    description.append(")");
    if (!title.isBlank()) description.append(": ").append(title);

    return Optional.of(
        new AlertEvent(
            SOURCE,
            description.toString(),
            null,
            codeUrl(run, fullName, cloneUrl),
            branch,
            timeWindow(run),
            blankToNull(run.path("html_url").asText(null)),
            new AlertEvent.WorkflowRun(fullName, runId),
            fingerprint(run, fullName, workflow, sha)));
  }

  /**
   * The same workflow failing again on the same commit is a repeat, such as a re-run; a new commit
   * is a new alert. Without a commit, re-runs of the same run (which keep its id) are the repeats.
   */
  private static String fingerprint(JsonNode run, String fullName, String workflow, String sha) {
    String workflowKey = run.path("workflow_id").asText(workflow);
    String commit = sha.isEmpty() ? "run:" + run.path("id").asText() : sha;
    return String.join("|", SOURCE, fullName.toLowerCase(Locale.ROOT), workflowKey, commit);
  }

  /**
   * Where the run's branch lives. A pull request from a fork runs on a branch that exists only in
   * the fork, so its code is read from the head repository; logs still come from the base.
   */
  private static String codeUrl(JsonNode run, String baseFullName, String baseCloneUrl) {
    JsonNode head = run.path("head_repository");
    String headFullName = head.path("full_name").asText("");
    if (headFullName.isEmpty()
        || headFullName.equalsIgnoreCase(baseFullName)
        || !FULL_NAME.matcher(headFullName).matches()) {
      return baseCloneUrl;
    }
    String headClone = head.path("clone_url").asText("");
    if (headClone.startsWith("https://")) return headClone;
    String headHtml = head.path("html_url").asText("");
    if (headHtml.startsWith("https://") && headHtml.endsWith("/" + headFullName)) {
      return headHtml + ".git";
    }
    return baseCloneUrl;
  }

  private static String timeWindow(JsonNode run) {
    try {
      Instant end = Instant.parse(run.path("updated_at").asText());
      Instant start = Instant.parse(run.path("run_started_at").asText(end.toString()));
      return start.minus(LOOKBACK) + " to " + end;
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  private static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s;
  }
}
