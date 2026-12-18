package com.rca.agent.history;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rca.agent.config.RcaProperties;
import com.rca.agent.history.PostmortemIssueException.Reason;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Opens a saved analysis's postmortem draft as a GitHub issue, so the team can track its action
 * items where they already work.
 *
 * <p>The caller's token ({@code X-GitHub-Token}) can open the issue in any repository it can write
 * to. Without one, the service's own {@code GITHUB_TOKEN} is used, but only for the analysis's
 * repository or {@code GIT_REPO_URL}, so the API can't be used to open issues anywhere that token
 * reaches. An analysis keeps the issue it was opened as in each repository: asking again for the
 * same repository returns that issue instead of opening a second one.
 */
@Service
public class PostmortemIssueService {

  /** GitHub refuses issue bodies over 65536 characters; this leaves room for the note. */
  static final int MAX_BODY_CHARS = 60_000;

  static final int MAX_TITLE_CHARS = 200;
  private static final String DEFAULT_API = "https://api.github.com";
  private static final Duration TIMEOUT = Duration.ofSeconds(20);
  private static final int SIMILAR = 3;
  private static final Logger log = LoggerFactory.getLogger(PostmortemIssueService.class);

  private static final String NAME = "[A-Za-z0-9_.-]+";
  private static final Pattern OWNER_REPO = Pattern.compile("^(" + NAME + ")/(" + NAME + ")$");
  private static final Pattern REPO_URL =
      Pattern.compile(
          "^(?:https?://(?:[^@/\\s]+@)?|ssh://(?:[^@/\\s]+@)?|git@)([^/:\\s]+)(?::\\d+)?[/:]("
              + NAME
              + ")/("
              + NAME
              + ")$");

  private final AnalysisHistoryService history;
  private final RcaProperties properties;
  private final HttpClient http;
  private final Clock clock;
  private final ObjectMapper mapper = new ObjectMapper();
  private final Map<String, Object> locks = new ConcurrentHashMap<>();

  @Autowired
  public PostmortemIssueService(AnalysisHistoryService history, RcaProperties properties) {
    this(
        history,
        properties,
        HttpClient.newBuilder().connectTimeout(TIMEOUT).build(),
        Clock.systemUTC());
  }

  PostmortemIssueService(
      AnalysisHistoryService history, RcaProperties properties, HttpClient http, Clock clock) {
    this.history = history;
    this.properties = properties;
    this.http = http;
    this.clock = clock;
  }

  /** The result of a request: the issue, and whether it was opened just now. */
  public record Outcome(PostmortemIssue issue, boolean created) {}

  /**
   * Opens the postmortem draft of a saved analysis as a GitHub issue, unless it already was.
   *
   * @param id the analysis id
   * @param requestedRepo {@code owner/name} or a repository URL, or blank for the analysis's own
   * @param callerToken the caller's GitHub token, or blank to use {@code GITHUB_TOKEN}
   * @return the issue, or empty when the analysis is unknown
   * @throws PostmortemIssueException when there is no token or repository, or GitHub refuses
   */
  public Optional<Outcome> open(String id, String requestedRepo, String callerToken) {
    Optional<AnalysisRecord> found = history.find(id);
    if (found.isEmpty()) return Optional.empty();
    AnalysisRecord record = found.get();

    boolean ownToken = !isBlank(callerToken);
    String token = ownToken ? callerToken.strip() : properties.getGit().getGithubToken();
    if (isBlank(token)) {
      throw new PostmortemIssueException(
          Reason.NO_TOKEN,
          "A GitHub token is needed: send X-GitHub-Token or set GITHUB_TOKEN on the service");
    }
    String repo = resolveRepo(record, requestedRepo, ownToken);

    // One request at a time per analysis, so two quick clicks can't open two issues.
    synchronized (locks.computeIfAbsent(id, key -> new Object())) {
      Optional<PostmortemIssue> existing =
          history.find(id).flatMap(current -> current.postmortemIssueIn(repo));
      if (existing.isPresent()) return Optional.of(new Outcome(existing.get(), false));

      List<SimilarAnalysis> similar = history.similarTo(id, SIMILAR).orElse(List.of());
      PostmortemIssue issue =
          create(repo, token, title(record), body(PostmortemRenderer.render(record, similar)));
      history.recordPostmortemIssue(id, issue);
      return Optional.of(new Outcome(issue, true));
    }
  }

  private String resolveRepo(AnalysisRecord record, String requestedRepo, boolean ownToken) {
    boolean anyHost = !DEFAULT_API.equals(stripSlash(apiUrl()));
    String own = parseRepo(record.repoPath(), anyHost);
    String configured = parseRepo(properties.getGit().getRepoUrl(), anyHost);
    if (isBlank(requestedRepo)) {
      String repo = own != null ? own : configured;
      if (repo == null) {
        throw new PostmortemIssueException(
            Reason.NO_REPOSITORY,
            "This analysis has no GitHub repository; say which one with repo, such as acme/shop");
      }
      return repo;
    }
    String repo = parseRepo(requestedRepo, anyHost);
    if (repo == null) {
      throw new PostmortemIssueException(
          Reason.NO_REPOSITORY,
          "repo must be owner/name or a GitHub repository URL, such as acme/shop");
    }
    if (!ownToken && !repo.equalsIgnoreCase(own) && !repo.equalsIgnoreCase(configured)) {
      throw new PostmortemIssueException(
          Reason.REPOSITORY_NOT_ALLOWED,
          "The service's GITHUB_TOKEN only opens issues in the analysis's repository or"
              + " GIT_REPO_URL; send your own token in X-GitHub-Token for "
              + repo);
    }
    return repo;
  }

  /**
   * Reads {@code owner/name} from a repository given as {@code owner/name} or as a URL.
   *
   * @param value the repository
   * @param anyHost whether hosts other than github.com count, as with GitHub Enterprise
   * @return {@code owner/name}, or {@code null} when it isn't a GitHub repository
   */
  static String parseRepo(String value, boolean anyHost) {
    if (isBlank(value)) return null;
    String trimmed = value.strip();
    while (trimmed.endsWith("/")) trimmed = trimmed.substring(0, trimmed.length() - 1);
    if (trimmed.endsWith(".git")) trimmed = trimmed.substring(0, trimmed.length() - 4);
    String owner;
    String name;
    Matcher url = REPO_URL.matcher(trimmed);
    Matcher plain = OWNER_REPO.matcher(trimmed);
    if (url.matches()) {
      String host = url.group(1).toLowerCase(Locale.ROOT);
      if (!anyHost && !host.equals("github.com") && !host.equals("www.github.com")) return null;
      owner = url.group(2);
      name = url.group(3);
    } else if (plain.matches()) {
      owner = plain.group(1);
      name = plain.group(2);
    } else {
      return null;
    }
    if (isDots(owner) || isDots(name)) return null;
    return owner + "/" + name;
  }

  private PostmortemIssue create(String repo, String token, String title, String body) {
    String url = stripSlash(apiUrl()) + "/repos/" + repo + "/issues";
    try {
      String json = mapper.writeValueAsString(Map.of("title", title, "body", body));
      HttpRequest request =
          HttpRequest.newBuilder(URI.create(url))
              .timeout(TIMEOUT)
              .header("Accept", "application/vnd.github+json")
              .header("X-GitHub-Api-Version", "2022-11-28")
              .header("Authorization", "Bearer " + token)
              .header("Content-Type", "application/json")
              .POST(HttpRequest.BodyPublishers.ofString(json))
              .build();
      HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() / 100 != 2) {
        throw new PostmortemIssueException(
            Reason.GITHUB_ERROR, refusal(response.statusCode(), repo));
      }
      JsonNode created = mapper.readTree(response.body());
      log.info("Opened postmortem issue {}#{}", repo, created.path("number").asInt());
      return new PostmortemIssue(
          repo, created.path("number").asInt(), created.path("html_url").asText(), clock.instant());
    } catch (IOException e) {
      throw new PostmortemIssueException(
          Reason.GITHUB_ERROR, "Could not reach GitHub to open the issue: " + e.getMessage());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new PostmortemIssueException(
          Reason.GITHUB_ERROR, "Interrupted while opening the issue");
    }
  }

  private static String refusal(int status, String repo) {
    return switch (status) {
      case 401 -> "GitHub did not accept the token (401)";
      case 403 -> "The token can't open issues in " + repo + ", or GitHub rate-limited it (403)";
      case 404 -> "GitHub has no repository " + repo + " that the token can see (404)";
      case 410 -> "Issues are turned off in " + repo + " (410)";
      default -> "GitHub refused to open the issue (" + status + ")";
    };
  }

  /** The issue title: the analysis's issue description on one line, kept short. */
  static String title(AnalysisRecord record) {
    String text = record.issueDescription() == null ? "" : record.issueDescription();
    text = text.replaceAll("\\s+", " ").strip();
    if (text.isEmpty()) text = "analysis " + PostmortemRenderer.fileName(record).replace(".md", "");
    if (text.length() > MAX_TITLE_CHARS) text = text.substring(0, MAX_TITLE_CHARS) + "…";
    return "Postmortem: " + text;
  }

  /** The issue body: the postmortem draft, cut to fit when it is too long for GitHub. */
  static String body(String markdown) {
    if (markdown.length() <= MAX_BODY_CHARS) return markdown;
    return markdown.substring(0, MAX_BODY_CHARS)
        + "\n\n_This draft was cut to fit a GitHub issue; download it from the RCA Agent for the"
        + " rest._\n";
  }

  private String apiUrl() {
    String url = properties.getAlerts().getGithub().getApiUrl();
    return isBlank(url) ? DEFAULT_API : url;
  }

  private static String stripSlash(String url) {
    return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
  }

  private static boolean isDots(String part) {
    return part.equals(".") || part.equals("..");
  }

  private static boolean isBlank(String s) {
    return s == null || s.isBlank();
  }
}
