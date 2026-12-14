package com.rca.agent.alert;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rca.agent.config.RcaProperties;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Downloads the logs of the failed jobs in a GitHub Actions run, so the analysis sees the actual
 * error output. Needs {@code GITHUB_TOKEN} with read access to Actions; without it, or when a call
 * fails, the analysis goes ahead without logs.
 */
@Component
public class GitHubActionsLogFetcher {

  private static final Logger log = LoggerFactory.getLogger(GitHubActionsLogFetcher.class);
  private static final Duration TIMEOUT = Duration.ofSeconds(20);
  private static final int MAX_JOBS = 3;
  private static final Pattern ERROR_LINE = Pattern.compile("^(\\S+Z)\\s+##\\[error\\](.*)$");

  private final RcaProperties properties;
  private final HttpClient http;
  private final ObjectMapper mapper = new ObjectMapper();

  @Autowired
  public GitHubActionsLogFetcher(RcaProperties properties) {
    this(
        properties,
        HttpClient.newBuilder()
            .connectTimeout(TIMEOUT)
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build());
  }

  GitHubActionsLogFetcher(RcaProperties properties, HttpClient http) {
    this.properties = properties;
    this.http = http;
  }

  /**
   * Returns the tail of each failed job's log, or {@code null} when logs can't be fetched.
   *
   * @param run the workflow run
   * @return log text with {@code ##[error]} lines marked as ERROR, or {@code null}
   */
  public String fetchFailedJobLogs(AlertEvent.WorkflowRun run) {
    return fetchFailedJobLogs(run, 0);
  }

  /**
   * Returns the tail of each failed job's log in one attempt of the run, or {@code null} when logs
   * can't be fetched.
   *
   * @param run the workflow run
   * @param attempt the attempt to read, or 0 for the latest
   * @return log text with {@code ##[error]} lines marked as ERROR, or {@code null}
   */
  public String fetchFailedJobLogs(AlertEvent.WorkflowRun run, int attempt) {
    var github = properties.getAlerts().getGithub();
    String token = properties.getGit().getGithubToken();
    if (run == null || !github.isFetchLogs() || token == null || token.isBlank()) return null;
    String base = stripSlash(github.getApiUrl());
    try {
      JsonNode jobs =
          mapper.readTree(
              get(
                  base
                      + "/repos/"
                      + run.repoFullName()
                      + "/actions/runs/"
                      + run.runId()
                      + (attempt > 0
                          ? "/attempts/" + attempt + "/jobs?per_page=100"
                          : "/jobs?filter=latest&per_page=100"),
                  token));
      List<String> sections = new ArrayList<>();
      for (JsonNode job : jobs.path("jobs")) {
        if (sections.size() >= MAX_JOBS) break;
        if (!"failure".equals(job.path("conclusion").asText())) continue;
        String text =
            get(
                base
                    + "/repos/"
                    + run.repoFullName()
                    + "/actions/jobs/"
                    + job.path("id").asLong()
                    + "/logs",
                token);
        sections.add(
            "=== Failed job: "
                + job.path("name").asText("job")
                + " ===\n"
                + tail(text, Math.max(1, github.getMaxLogLines())));
      }
      return sections.isEmpty() ? null : String.join("\n", sections);
    } catch (IOException e) {
      log.warn("Could not fetch logs for run {}: {}", run.runId(), e.getMessage());
      return null;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return null;
    }
  }

  /**
   * Reads one workflow run from the GitHub API. Works without {@code GITHUB_TOKEN} for public
   * repositories.
   *
   * @param repoFullName {@code owner/name}
   * @param runId the run id
   * @return the run as GitHub returns it
   * @throws GitHubApiException when GitHub answers with an error status
   * @throws IOException when GitHub can't be reached
   * @throws InterruptedException when the thread is interrupted while waiting
   */
  public JsonNode fetchRun(String repoFullName, long runId)
      throws IOException, InterruptedException {
    return fetchRun(repoFullName, runId, 0);
  }

  /**
   * Reads one attempt of a workflow run from the GitHub API.
   *
   * @param repoFullName {@code owner/name}
   * @param runId the run id
   * @param attempt the attempt to read, or 0 for the latest
   * @return the run as GitHub returns it for that attempt
   * @throws GitHubApiException when GitHub answers with an error status
   * @throws IOException when GitHub can't be reached
   * @throws InterruptedException when the thread is interrupted while waiting
   */
  public JsonNode fetchRun(String repoFullName, long runId, int attempt)
      throws IOException, InterruptedException {
    String base = stripSlash(properties.getAlerts().getGithub().getApiUrl());
    String path = "/repos/" + repoFullName + "/actions/runs/" + runId;
    if (attempt > 0) path += "/attempts/" + attempt;
    return mapper.readTree(get(base + path, properties.getGit().getGithubToken()));
  }

  private String get(String url, String token) throws IOException, InterruptedException {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create(url))
            .timeout(TIMEOUT)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .GET();
    if (token != null && !token.isBlank()) builder.header("Authorization", "Bearer " + token);
    HttpResponse<String> response =
        http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    if (response.statusCode() / 100 != 2) {
      throw new GitHubApiException(response.statusCode(), isRateLimited(response));
    }
    return response.body();
  }

  /**
   * Whether GitHub refused a call because of a rate limit: 429, or 403 with no requests left or a
   * {@code retry-after} header, as GitHub documents for primary and secondary limits.
   */
  static boolean isRateLimited(HttpResponse<?> response) {
    int status = response.statusCode();
    if (status == 429) return true;
    if (status != 403) return false;
    var headers = response.headers();
    return headers.firstValue("retry-after").isPresent()
        || headers.firstValue("x-ratelimit-remaining").map("0"::equals).orElse(false);
  }

  /** GitHub answered a call with an error status. */
  public static final class GitHubApiException extends IOException {

    private final int status;
    private final boolean rateLimited;

    GitHubApiException(int status) {
      this(status, false);
    }

    GitHubApiException(int status, boolean rateLimited) {
      super("GitHub API returned " + status + (rateLimited ? " (rate limited)" : ""));
      this.status = status;
      this.rateLimited = rateLimited;
    }

    /**
     * Returns whether GitHub refused the call because of a rate limit.
     *
     * @return {@code true} for a rate limit
     */
    public boolean rateLimited() {
      return rateLimited;
    }

    /**
     * Returns the HTTP status GitHub answered with.
     *
     * @return the status code
     */
    public int status() {
      return status;
    }
  }

  static String tail(String text, int maxLines) {
    List<String> lines = Arrays.asList(text.split("\r?\n"));
    List<String> kept = lines.subList(Math.max(0, lines.size() - maxLines), lines.size());
    List<String> out = new ArrayList<>(kept.size());
    for (String line : kept) {
      Matcher m = ERROR_LINE.matcher(line);
      out.add(m.matches() ? m.group(1) + " ERROR " + m.group(2).trim() : line);
    }
    return String.join("\n", out);
  }

  private static String stripSlash(String url) {
    return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
  }
}
