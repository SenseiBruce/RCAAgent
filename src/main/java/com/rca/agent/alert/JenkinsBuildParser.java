package com.rca.agent.alert;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Turns a Jenkins Notification plugin delivery (JSON format) into an {@link AlertEvent}.
 *
 * <p>Only builds that ended {@code FAILURE} or {@code UNSTABLE} start an analysis, at the {@code
 * COMPLETED} or {@code FINALIZED} phase (the plugin sends both; the second is a repeat). The build
 * becomes one log line such as {@code 2026-12-22T10:00:00Z ERROR [Jenkins shop/main #42] Build
 * FAILURE}, followed by the console lines the plugin sends when its "Log" setting is above zero.
 *
 * <p>The repository analyzed is the build's own https repository unless an override is set, else
 * {@code rca.git.repo-url}. The commit window runs from a day before the build started to when it
 * ended.
 */
public final class JenkinsBuildParser {

  static final String SOURCE = "jenkins";

  /** Most console lines kept, from the end of the log. */
  static final int MAX_LOG_LINES = 500;

  private static final Set<String> FINISHED = Set.of("COMPLETED", "FINALIZED");
  private static final Set<String> FAILED = Set.of("FAILURE", "UNSTABLE");
  private static final int MAX_VALUE_CHARS = 300;
  private static final int MAX_LINE_CHARS = 2000;
  private static final Duration LOOKBACK = Duration.ofHours(24);
  private static final Duration UNKNOWN_LENGTH = Duration.ofHours(1);
  private static final Pattern LINE_BREAKS = Pattern.compile("[\\r\\n\\t]+");
  private static final Pattern SAFE_BRANCH = Pattern.compile("[A-Za-z0-9._/-]{1,200}");
  private static final Pattern COMMIT = Pattern.compile("[0-9a-fA-F]{7,64}");

  private JenkinsBuildParser() {}

  /**
   * Parses a Notification plugin delivery.
   *
   * @param payload the webhook JSON
   * @param override repository to analyze for every build, or {@code null}
   * @param fallback repository to analyze when the build names no https repository, or {@code null}
   * @param now the time to use when the build carries no start time
   * @return the alert, or empty when the build did not fail or has not finished
   */
  public static Optional<AlertEvent> parse(
      JsonNode payload, String override, String fallback, Instant now) {
    JsonNode build = payload.path("build");
    String phase = build.path("phase").asText("").toUpperCase(Locale.ROOT);
    String status = build.path("status").asText("").toUpperCase(Locale.ROOT);
    if (!FINISHED.contains(phase) || !FAILED.contains(status)) return Optional.empty();

    String job = clean(firstNonBlank(payload.path("full_name"), payload.path("name")));
    if (job.isBlank()) job = clean(payload.path("display_name").asText(""));
    if (job.isBlank()) job = "job";
    long number = build.path("number").asLong(0);
    JsonNode scm = build.path("scm");
    String branch = branch(scm.path("branch").asText(""));
    String commit = scm.path("commit").asText("").strip();
    if (!COMMIT.matcher(commit).matches()) commit = "";
    String shortSha = commit.length() > 8 ? commit.substring(0, 8) : commit;

    Instant started = epochMillis(build.path("timestamp"));
    long durationMs = build.path("duration").asLong(0);
    Instant ended = null;
    if (started != null) {
      ended = durationMs > 0 ? started.plusMillis(durationMs) : started.plus(UNKNOWN_LENGTH);
    }

    StringBuilder tag = new StringBuilder("Jenkins ").append(job);
    if (number > 0) tag.append(" #").append(number);
    StringBuilder logs =
        new StringBuilder()
            .append(started == null ? now : started)
            .append(' ')
            .append("UNSTABLE".equals(status) ? "WARN" : "ERROR")
            .append(" [")
            .append(tag)
            .append("] Build ")
            .append(status);
    if (branch != null) logs.append(" on ").append(branch);
    if (!shortSha.isEmpty()) logs.append(" at ").append(shortSha);
    appendConsole(logs, build.path("log"));

    StringBuilder description =
        new StringBuilder("Jenkins build ")
            .append(job)
            .append(number > 0 ? " #" + number : "")
            .append("UNSTABLE".equals(status) ? " is unstable" : " failed");
    if (branch != null) description.append(" on branch ").append(branch);
    if (!shortSha.isEmpty()) description.append(" (commit ").append(shortSha).append(')');

    String repo = override != null ? override : httpsOrDefault(scm.path("url"), fallback);
    return Optional.of(
        new AlertEvent(
            SOURCE,
            description.toString(),
            logs.toString(),
            repo,
            branch,
            started == null ? null : started.minus(LOOKBACK) + " to " + ended,
            webLink(build.path("full_url").asText(null)),
            null,
            fingerprint(payload, job, commit, number)));
  }

  /**
   * The same job failing again on the same commit is a repeat, such as a rebuild or the plugin's
   * {@code FINALIZED} copy of a {@code COMPLETED} delivery; a new commit is a new alert. Without a
   * commit, only copies of the same build are repeats.
   */
  private static String fingerprint(JsonNode payload, String job, String commit, long number) {
    String jobKey = payload.path("url").asText("");
    if (jobKey.isBlank()) jobKey = job;
    jobKey = jobKey.toLowerCase(Locale.ROOT);
    if (!commit.isEmpty()) return SOURCE + "|" + jobKey + "|" + commit.toLowerCase(Locale.ROOT);
    return number > 0 ? SOURCE + "|" + jobKey + "|#" + number : null;
  }

  /** Adds the console lines the plugin sent, keeping the last {@link #MAX_LOG_LINES}. */
  private static void appendConsole(StringBuilder logs, JsonNode node) {
    List<String> lines = new ArrayList<>();
    if (node.isArray()) {
      for (JsonNode line : node) {
        if (line.isValueNode()) lines.addAll(List.of(line.asText("").split("\\R")));
      }
    } else if (node.isTextual()) {
      lines.addAll(List.of(node.asText().split("\\R")));
    }
    lines.removeIf(String::isBlank);
    int skipped = Math.max(0, lines.size() - MAX_LOG_LINES);
    if (skipped > 0) {
      logs.append("\nWARN ").append(skipped).append(" earlier console lines not shown");
    }
    for (String raw : lines.subList(skipped, lines.size())) {
      String line = raw.stripTrailing();
      if (line.length() > MAX_LINE_CHARS) line = line.substring(0, MAX_LINE_CHARS) + "…";
      logs.append('\n').append(line);
    }
  }

  /**
   * The branch name without a remote or ref prefix, such as {@code main} for {@code origin/main};
   * {@code null} when it is missing or not a plain branch name.
   */
  static String branch(String raw) {
    String name = raw.strip();
    for (String prefix : List.of("refs/heads/", "refs/remotes/origin/", "remotes/origin/")) {
      if (name.startsWith(prefix)) {
        name = name.substring(prefix.length());
        break;
      }
    }
    if (name.startsWith("origin/")) name = name.substring("origin/".length());
    if (name.startsWith("*/")) name = name.substring(2);
    return SAFE_BRANCH.matcher(name).matches() && !name.contains("..") ? name : null;
  }

  private static String httpsOrDefault(JsonNode url, String fallback) {
    String value = url.asText("").strip();
    return value.startsWith("https://") ? value : fallback;
  }

  /** Jenkins is often reached over plain http inside a network, so both are linked. */
  private static String webLink(String url) {
    if (url == null) return null;
    String value = url.strip();
    return value.startsWith("https://") || value.startsWith("http://") ? value : null;
  }

  private static Instant epochMillis(JsonNode node) {
    long millis = node.asLong(0);
    return millis > 0 ? Instant.ofEpochMilli(millis) : null;
  }

  private static String firstNonBlank(JsonNode first, JsonNode second) {
    String value = first.asText("");
    return value.isBlank() ? second.asText("") : value;
  }

  /** Keeps a value on one line and short, so it can't add log lines of its own. */
  private static String clean(String value) {
    String oneLine = LINE_BREAKS.matcher(value).replaceAll(" ").trim();
    return oneLine.length() > MAX_VALUE_CHARS
        ? oneLine.substring(0, MAX_VALUE_CHARS) + "…"
        : oneLine;
  }
}
