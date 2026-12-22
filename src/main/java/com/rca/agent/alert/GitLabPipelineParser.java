package com.rca.agent.alert;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Turns a GitLab {@code Pipeline Hook} delivery into an {@link AlertEvent}. Only pipelines whose
 * status is {@code failed} produce an event.
 *
 * <p>The pipeline becomes a log line such as {@code 2026-12-13T10:05:00Z ERROR [GitLab pipeline
 * #42] acme/shop ref=main commit=1a2b3c4d: Fix checkout totals}, followed by one line per failed
 * job with its stage and GitLab's failure reason. A job that is allowed to fail is logged as a
 * warning.
 */
public final class GitLabPipelineParser {

  static final String SOURCE = "gitlab-ci";

  /** Most failed jobs listed as log lines. */
  static final int MAX_JOBS = 50;

  private static final int MAX_VALUE_CHARS = 300;
  private static final Duration LOOKBACK = Duration.ofHours(24);
  private static final Pattern LINE_BREAKS = Pattern.compile("[\\r\\n\\t]+");

  /** GitLab's older timestamp layout, as in {@code 2026-12-13 10:00:00 UTC}. */
  private static final DateTimeFormatter GITLAB_TIME =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.ROOT);

  private GitLabPipelineParser() {}

  /**
   * Parses a pipeline event.
   *
   * @param payload the webhook JSON
   * @param repoOverride repository to analyze instead of the pipeline's project, or {@code null}
   * @param fallbackRepo repository to analyze when the project has no https URL, or {@code null}
   * @return the alert, or empty when the pipeline did not fail or the payload isn't a pipeline
   */
  public static Optional<AlertEvent> parse(
      JsonNode payload, String repoOverride, String fallbackRepo) {
    if (!"pipeline".equals(text(payload.path("object_kind")))) return Optional.empty();
    JsonNode pipeline = payload.path("object_attributes");
    if (!"failed".equals(text(pipeline.path("status")))) return Optional.empty();

    JsonNode project = payload.path("project");
    String projectPath = clean(text(project.path("path_with_namespace")));
    if (projectPath.isBlank()) projectPath = clean(text(project.path("name")));
    if (projectPath.isBlank()) projectPath = "project";
    long pipelineId = pipeline.path("id").asLong(0);
    String number = pipelineId > 0 ? Long.toString(pipelineId) : "";
    String ref = clean(text(pipeline.path("ref")));
    boolean tag = pipeline.path("tag").asBoolean(false);
    String sha = clean(text(pipeline.path("sha")));
    String shortSha = sha.length() > 8 ? sha.substring(0, 8) : sha;
    String commitTitle = clean(text(payload.path("commit").path("title")));
    Instant created = parseTime(pipeline.path("created_at"));
    Instant finished = parseTime(pipeline.path("finished_at"));

    StringBuilder description = new StringBuilder("GitLab pipeline");
    if (!number.isBlank()) description.append(" #").append(clean(number));
    description.append(" failed in ").append(projectPath);
    if (!ref.isBlank()) description.append(tag ? " for tag " : " on branch ").append(ref);
    JsonNode mergeRequest = payload.path("merge_request");
    if (mergeRequest.isObject() && mergeRequest.path("iid").canConvertToLong()) {
      long iid = mergeRequest.path("iid").asLong();
      description.append(" (merge request !").append(iid).append(')');
    }
    if (!shortSha.isEmpty()) description.append(", commit ").append(shortSha);
    if (!commitTitle.isBlank()) description.append(": ").append(commitTitle);

    Instant at = finished != null ? finished : created;
    StringBuilder logs = new StringBuilder();
    logs.append(at == null ? Instant.now() : at).append(" ERROR [GitLab pipeline");
    if (!number.isBlank()) logs.append(" #").append(clean(number));
    logs.append("] ").append(projectPath);
    if (!ref.isBlank()) logs.append(" ref=").append(ref);
    if (!shortSha.isEmpty()) logs.append(" commit=").append(shortSha);
    logs.append(": ").append(commitTitle.isBlank() ? "pipeline failed" : commitTitle);
    appendFailedJobs(logs, payload.path("builds"), at);

    String window = null;
    if (created != null || finished != null) {
      Instant start = created != null ? created : finished;
      Instant end = finished != null ? finished : start.plus(Duration.ofHours(1));
      window = start.minus(LOOKBACK) + " to " + end;
    }

    return Optional.of(
        new AlertEvent(
            SOURCE,
            description.toString(),
            logs.toString(),
            repo(project, repoOverride, fallbackRepo),
            ref.isBlank() || tag ? null : ref,
            window,
            https(text(pipeline.path("url"))),
            null,
            fingerprint(project, projectPath, pipeline, sha, pipelineId)));
  }

  /** Adds one log line per failed job, at most {@link #MAX_JOBS}. */
  private static void appendFailedJobs(StringBuilder logs, JsonNode builds, Instant fallback) {
    if (!builds.isArray()) return;
    int kept = 0;
    int more = 0;
    for (JsonNode job : builds) {
      if (!"failed".equals(text(job.path("status")))) continue;
      if (kept == MAX_JOBS) {
        more++;
        continue;
      }
      Instant at = parseTime(job.path("finished_at"));
      if (at == null) at = fallback;
      boolean allowed = job.path("allow_failure").asBoolean(false);
      logs.append('\n').append(at == null ? Instant.now() : at);
      logs.append(allowed ? " WARN" : " ERROR").append(" [GitLab job");
      String id = text(job.path("id"));
      if (!id.isBlank()) logs.append(" #").append(clean(id));
      String name = clean(text(job.path("name")));
      logs.append("] ").append(name.isBlank() ? "job" : name);
      String stage = clean(text(job.path("stage")));
      if (!stage.isBlank()) logs.append(" stage=").append(stage);
      String reason = clean(text(job.path("failure_reason")));
      if (!reason.isBlank()) logs.append(" reason=").append(reason);
      String runner = clean(text(job.path("runner").path("description")));
      if (!runner.isBlank()) logs.append(" runner=").append(runner);
      logs.append(": job failed");
      if (allowed) logs.append(" (allowed to fail)");
      kept++;
    }
    if (more > 0) logs.append("\nWARN ").append(more).append(" more failed jobs not shown");
  }

  /**
   * The configured repository wins; else the project's own https clone URL; else the fallback, so
   * an http-only self-managed instance still gets {@code GIT_REPO_URL}.
   */
  private static String repo(JsonNode project, String repoOverride, String fallbackRepo) {
    if (repoOverride != null) return repoOverride;
    String clone = https(text(project.path("git_http_url")));
    if (clone != null) return clone;
    String web = https(text(project.path("web_url")));
    if (web != null) return web.endsWith(".git") ? web : web + ".git";
    return fallbackRepo;
  }

  /**
   * A retry of the same pipeline, or a new pipeline for the same commit and trigger, is a repeat; a
   * new commit is a new alert. Without a commit, the pipeline id tells repeats apart.
   */
  private static String fingerprint(
      JsonNode project, String projectPath, JsonNode pipeline, String sha, long pipelineId) {
    String projectKey = text(project.path("id"));
    if (projectKey.isBlank()) projectKey = projectPath.toLowerCase(Locale.ROOT);
    if (!sha.isEmpty()) {
      String trigger = text(pipeline.path("source"));
      return String.join("|", SOURCE, projectKey, trigger, sha);
    }
    return pipelineId > 0 ? String.join("|", SOURCE, projectKey, "pipeline:" + pipelineId) : null;
  }

  /** A value as text; {@code null}, objects and arrays read as empty. */
  private static String text(JsonNode node) {
    return node.isValueNode() && !node.isNull() ? node.asText() : "";
  }

  /** GitLab sends {@code 2026-12-13 10:00:00 UTC}; newer versions may send ISO-8601. */
  static Instant parseTime(JsonNode node) {
    String value = node.isTextual() ? node.asText().trim() : "";
    if (value.isEmpty()) return null;
    try {
      return LocalDateTime.parse(value, GITLAB_TIME).toInstant(ZoneOffset.UTC);
    } catch (DateTimeParseException e) {
      // try ISO-8601 next
    }
    try {
      return OffsetDateTime.parse(value).toInstant();
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  private static String https(String url) {
    return url.startsWith("https://") && !LINE_BREAKS.matcher(url).find() ? url : null;
  }

  /** Keeps a value on one line and short, so it can't add log lines of its own. */
  private static String clean(String value) {
    String oneLine = LINE_BREAKS.matcher(value).replaceAll(" ").trim();
    return oneLine.length() > MAX_VALUE_CHARS
        ? oneLine.substring(0, MAX_VALUE_CHARS) + "…"
        : oneLine;
  }
}
