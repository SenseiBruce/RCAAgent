package com.rca.agent.alert;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.rca.agent.config.RcaProperties;
import com.rca.agent.model.RcaResponse;
import com.rca.agent.service.RcaService;
import java.io.IOException;
import java.net.URI;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Analyzes a GitHub Actions run from its link, the same way the GitHub webhook would have: the
 * run's failed jobs' logs, its repository and branch, and the commits from the day before it.
 */
@Service
public class GitHubRunAnalyzer {

  private static final Logger log = LoggerFactory.getLogger(GitHubRunAnalyzer.class);
  private static final Pattern RUN_LINK =
      Pattern.compile("https://[^\\s<>()\\[\\]\"'`]+/actions/runs/\\d+[^\\s<>()\\[\\]\"'`]*");
  private static final Pattern RUN_PATH =
      Pattern.compile(
          "^/([\\w.-]+)/([\\w.-]+)/actions/runs/(\\d{1,19})(?:/attempts/(\\d{1,9})|/job/\\d+)?/?$");

  private final RcaProperties properties;
  private final GitHubActionsLogFetcher fetcher;
  private final RcaService rcaService;

  /**
   * Creates the analyzer.
   *
   * @param properties application settings
   * @param fetcher reads runs and their logs from GitHub
   * @param rcaService runs and saves the analysis
   */
  public GitHubRunAnalyzer(
      RcaProperties properties, GitHubActionsLogFetcher fetcher, RcaService rcaService) {
    this.properties = properties;
    this.fetcher = fetcher;
    this.rcaService = rcaService;
  }

  /**
   * Fetches the run, checks that it failed and analyzes it. The result is saved to history.
   *
   * @param runUrl the run's link
   * @return the analysis
   * @throws IllegalArgumentException when the link isn't a run on the configured GitHub
   * @throws GitHubRunException when the run can't be read or didn't fail
   */
  public RcaResponse analyze(String runUrl) {
    return analyzeRun(runUrl).response();
  }

  /**
   * Like {@link #analyze(String)}, and also returns what was read from the run.
   *
   * @param runUrl the run's link
   * @return the run's details and the analysis
   * @throws IllegalArgumentException when the link isn't a run on the configured GitHub
   * @throws GitHubRunException when the run can't be read or didn't fail
   */
  public RunAnalysis analyzeRun(String runUrl) {
    String webHost = webHost(properties.getAlerts().getGithub().getApiUrl());
    RunRef ref =
        parseRunUrl(runUrl, webHost)
            .orElseThrow(
                () ->
                    new IllegalArgumentException(
                        "Give the link to a GitHub Actions run on "
                            + webHost
                            + ", such as https://"
                            + webHost
                            + "/owner/repo/actions/runs/123"));

    JsonNode run = fetch(ref);
    String status = run.path("status").asText("");
    if (!"completed".equals(status)) {
      throw new GitHubRunException(
          GitHubRunException.Reason.NOT_FINISHED,
          "Run " + ref.runId() + " hasn't finished yet. Try again when it has.");
    }

    AlertEvent event =
        GitHubWorkflowRunParser.parse(payload(run, ref, webHost))
            .orElseThrow(
                () ->
                    new GitHubRunException(
                        GitHubRunException.Reason.DID_NOT_FAIL,
                        "Run "
                            + ref.runId()
                            + " finished with '"
                            + run.path("conclusion").asText("no result")
                            + "', so there is no failure to analyze."));

    String logs = fetcher.fetchFailedJobLogs(event.workflowRun(), ref.attempt());
    log.info(
        "Analyzing GitHub Actions run {} (attempt {}) of {}",
        ref.runId(),
        ref.attempt() == 0 ? "latest" : ref.attempt(),
        ref.repoFullName());
    return new RunAnalysis(event, rcaService.analyze(event.toRequest(logs), event.source()));
  }

  /**
   * Finds the first link to a GitHub Actions run on the configured GitHub in some text, such as a
   * chat message.
   *
   * @param text the text to search
   * @return the link, or empty when there is none
   */
  public Optional<String> findRunLink(String text) {
    if (text == null || text.isBlank()) return Optional.empty();
    String webHost = webHost(properties.getAlerts().getGithub().getApiUrl());
    Matcher m = RUN_LINK.matcher(text);
    while (m.find()) {
      String link = m.group().replaceAll("[.,;:!?*_]+$", "");
      if (parseRunUrl(link, webHost).isPresent()) return Optional.of(link);
    }
    return Optional.empty();
  }

  private JsonNode fetch(RunRef ref) {
    try {
      return fetcher.fetchRun(ref.repoFullName(), ref.runId(), ref.attempt());
    } catch (GitHubActionsLogFetcher.GitHubApiException e) {
      if (e.rateLimited()) {
        throw new GitHubRunException(
            GitHubRunException.Reason.GITHUB_ERROR,
            "GitHub is limiting requests from this service right now. Try again in a few"
                + " minutes, or set GITHUB_TOKEN for a higher limit.");
      }
      if (e.status() == 404 || e.status() == 401 || e.status() == 403) {
        throw new GitHubRunException(
            GitHubRunException.Reason.NOT_FOUND,
            "GitHub has no run "
                + ref.runId()
                + " in "
                + ref.repoFullName()
                + " that this service can read. For a private repository, set GITHUB_TOKEN"
                + " with read access to Actions.");
      }
      throw githubError(e);
    } catch (IOException e) {
      throw githubError(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw githubError(e);
    }
  }

  private static GitHubRunException githubError(Exception e) {
    return new GitHubRunException(
        GitHubRunException.Reason.GITHUB_ERROR,
        "Could not read the run from GitHub: " + e.getMessage());
  }

  /**
   * Wraps a run from the REST API in the shape of a {@code workflow_run} webhook, so it is parsed
   * the same way.
   */
  private static JsonNode payload(JsonNode run, RunRef ref, String webHost) {
    ObjectNode payload = JsonNodeFactory.instance.objectNode();
    payload.put("action", "completed");
    payload.set("workflow_run", run);
    ObjectNode repository = payload.putObject("repository");
    repository.put("full_name", ref.repoFullName());
    String html = run.path("repository").path("html_url").asText("");
    String expected = "https://" + webHost + "/" + ref.repoFullName();
    repository.put("clone_url", (html.equalsIgnoreCase(expected) ? html : expected) + ".git");
    return payload;
  }

  /**
   * Reads the repository and run id from a run link.
   *
   * @param runUrl the link
   * @param webHost the GitHub host links must point at, such as {@code github.com}
   * @return the run, or empty when the link isn't a run on that host
   */
  static Optional<RunRef> parseRunUrl(String runUrl, String webHost) {
    if (runUrl == null) return Optional.empty();
    URI uri;
    try {
      uri = URI.create(runUrl.trim());
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
    String authority = uri.getRawAuthority();
    if (!"https".equalsIgnoreCase(uri.getScheme())
        || authority == null
        || uri.getRawUserInfo() != null
        || !authority.equalsIgnoreCase(webHost)
        || uri.getRawPath() == null) {
      return Optional.empty();
    }
    Matcher m = RUN_PATH.matcher(uri.getRawPath());
    if (!m.matches() || isDotSegment(m.group(1)) || isDotSegment(m.group(2))) {
      return Optional.empty();
    }
    long runId;
    try {
      runId = Long.parseLong(m.group(3));
    } catch (NumberFormatException e) {
      return Optional.empty();
    }
    if (runId <= 0) return Optional.empty();
    int attempt = m.group(4) == null ? 0 : Integer.parseInt(m.group(4));
    if (m.group(4) != null && attempt <= 0) return Optional.empty();
    return Optional.of(new RunRef(m.group(1) + "/" + m.group(2), runId, attempt));
  }

  private static boolean isDotSegment(String segment) {
    return ".".equals(segment) || "..".equals(segment);
  }

  /**
   * Where GitHub's web pages live for an API address: {@code github.com} for {@code
   * api.github.com}, and the server's own host for GitHub Enterprise ({@code
   * https://ghe.example.com/api/v3}).
   *
   * @param apiUrl the configured API address
   * @return host, with its port when the address has one
   */
  static String webHost(String apiUrl) {
    URI uri = URI.create(apiUrl);
    String authority = uri.getRawAuthority() == null ? "" : uri.getRawAuthority();
    String lower = authority.toLowerCase(Locale.ROOT);
    return "api.github.com".equals(lower) ? "github.com" : lower;
  }

  /**
   * A run's details and its analysis.
   *
   * @param event what was read from the run: repository, branch, link and description
   * @param response the analysis, saved to history
   */
  public record RunAnalysis(AlertEvent event, RcaResponse response) {}

  /**
   * A run named by a link.
   *
   * @param repoFullName {@code owner/name}
   * @param runId the run id
   * @param attempt the attempt the link names, or 0 for the latest
   */
  record RunRef(String repoFullName, long runId, int attempt) {

    RunRef(String repoFullName, long runId) {
      this(repoFullName, runId, 0);
    }
  }
}
