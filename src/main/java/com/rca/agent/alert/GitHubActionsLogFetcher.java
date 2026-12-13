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
                      + "/jobs?filter=latest&per_page=100",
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
    String base = stripSlash(properties.getAlerts().getGithub().getApiUrl());
    return mapper.readTree(
        get(
            base + "/repos/" + repoFullName + "/actions/runs/" + runId,
            properties.getGit().getGithubToken()));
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
      throw new GitHubApiException(response.statusCode());
    }
    return response.body();
  }

  /** GitHub answered a call with an error status. */
  public static final class GitHubApiException extends IOException {

    private final int status;

    GitHubApiException(int status) {
      super("GitHub API returned " + status);
      this.status = status;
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
