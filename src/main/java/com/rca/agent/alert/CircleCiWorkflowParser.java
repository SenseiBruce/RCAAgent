package com.rca.agent.alert;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Turns a CircleCI {@code workflow-completed} webhook into an {@link AlertEvent}. Only workflows
 * that ended {@code failed} or {@code error} produce an event.
 *
 * <p>The repository analyzed is the one the pipeline's code came from (the fork, for a pull request
 * from a fork), unless an override is set. The commit window runs from a day before the workflow
 * started to when it stopped.
 */
public final class CircleCiWorkflowParser {

  static final String SOURCE = "circleci";

  /** The event type CircleCI sends when a workflow ends. */
  static final String WORKFLOW_COMPLETED = "workflow-completed";

  private static final Set<String> FAILED = Set.of("failed", "error");
  private static final Duration LOOKBACK = Duration.ofHours(24);

  private CircleCiWorkflowParser() {}

  /**
   * Parses a {@code workflow-completed} payload.
   *
   * @param payload the webhook JSON
   * @param override repository to analyze for every workflow, or {@code null}
   * @param fallback repository to analyze when the pipeline names no https repository, or {@code
   *     null}
   * @return the alert, or empty when the workflow did not fail or the payload is not a workflow
   */
  public static Optional<AlertEvent> parse(JsonNode payload, String override, String fallback) {
    if (!WORKFLOW_COMPLETED.equals(payload.path("type").asText())) return Optional.empty();
    JsonNode workflow = payload.path("workflow");
    String status = workflow.path("status").asText("").toLowerCase(Locale.ROOT);
    if (!FAILED.contains(status)) return Optional.empty();

    JsonNode pipeline = payload.path("pipeline");
    JsonNode vcs = pipeline.path("vcs");
    String project = payload.path("project").path("slug").asText("");
    String projectName = projectName(payload.path("project"), project);
    String name = workflow.path("name").asText("workflow");
    String branch = blankToNull(vcs.path("branch").asText(null));
    String tag = blankToNull(vcs.path("tag").asText(null));
    String sha = vcs.path("revision").asText("");
    String shortSha = sha.length() > 8 ? sha.substring(0, 8) : sha;
    String subject = vcs.path("commit").path("subject").asText("").strip();

    StringBuilder description =
        new StringBuilder("CircleCI workflow '")
            .append(name)
            .append("' ")
            .append("error".equals(status) ? "errored" : "failed");
    if (!projectName.isEmpty()) description.append(" in ").append(projectName);
    if (branch != null) {
      description.append(" on branch ").append(branch);
    } else if (tag != null) {
      description.append(" on tag ").append(tag);
    }
    long number = pipeline.path("number").asLong(0);
    StringBuilder details = new StringBuilder();
    if (number > 0) details.append("pipeline #").append(number);
    if (!shortSha.isEmpty()) {
      details.append(details.isEmpty() ? "" : ", ").append("commit ").append(shortSha);
    }
    if (!details.isEmpty()) description.append(" (").append(details).append(")");
    if (!subject.isEmpty()) description.append(": ").append(firstLine(subject));

    String repo = override != null ? override : repoUrl(vcs, fallback);
    return Optional.of(
        new AlertEvent(
            SOURCE,
            description.toString(),
            null,
            repo,
            branch,
            timeWindow(workflow),
            httpsOrNull(workflow.path("url").asText(null)),
            null,
            fingerprint(payload, project, name, sha)));
  }

  /**
   * The same workflow failing again on the same commit is a repeat, such as a rerun of the failed
   * jobs; a new commit is a new alert. Without a commit, reruns of the same pipeline are repeats;
   * without either, repeats can't be told apart.
   */
  private static String fingerprint(JsonNode payload, String project, String name, String sha) {
    String projectKey = project.isEmpty() ? payload.path("project").path("id").asText("") : project;
    String pipelineId = payload.path("pipeline").path("id").asText("");
    if (sha.isEmpty() && pipelineId.isEmpty()) return null;
    String commit = sha.isEmpty() ? "pipeline:" + pipelineId : sha;
    return String.join(
        "|", SOURCE, projectKey.toLowerCase(Locale.ROOT), name.toLowerCase(Locale.ROOT), commit);
  }

  /** {@code org/repo} from a slug such as {@code gh/org/repo}, or the project's name. */
  private static String projectName(JsonNode project, String slug) {
    String[] parts = slug.split("/", 3);
    if (parts.length == 3 && !parts[1].isBlank() && !parts[2].isBlank()) {
      return parts[1] + "/" + parts[2];
    }
    return project.path("name").asText("");
  }

  /** Where the pipeline's code lives: the origin repository, else the target, if https. */
  private static String repoUrl(JsonNode vcs, String fallback) {
    String origin = httpsOrNull(vcs.path("origin_repository_url").asText(null));
    if (origin != null) return origin;
    String target = httpsOrNull(vcs.path("target_repository_url").asText(null));
    return target != null ? target : fallback;
  }

  private static String timeWindow(JsonNode workflow) {
    try {
      Instant end = Instant.parse(workflow.path("stopped_at").asText());
      Instant start = Instant.parse(workflow.path("created_at").asText(end.toString()));
      return start.minus(LOOKBACK) + " to " + end;
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  private static String firstLine(String text) {
    int newline = text.indexOf('\n');
    return newline < 0 ? text : text.substring(0, newline).strip();
  }

  private static String httpsOrNull(String url) {
    return url != null && url.startsWith("https://") ? url : null;
  }

  private static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s;
  }
}
