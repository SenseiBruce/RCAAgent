package com.rca.agent.alert;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rca.agent.config.RcaProperties;
import com.rca.agent.model.RcaResponse;
import com.rca.agent.service.RcaService;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Checks and parses alert webhooks, then runs each analysis in the background: fetch extra logs
 * when possible, analyze (which saves to history), and post the result to Slack and Teams.
 *
 * <p>A webhook stays off until its secret is set. Work is queued on a small bounded pool; when the
 * queue is full the webhook answers 503 so the sender retries later.
 *
 * <p>A repeat of an alert that started an analysis within the dedup window (the same failing
 * commit, or the same Sentry issue) is answered 200 and skipped, so a re-run or an alert that fires
 * every few minutes doesn't pay for the same analysis again. A failed analysis doesn't count.
 */
@Service
public class AlertService {

  /** Largest webhook body accepted, in bytes. */
  public static final int MAX_BODY_BYTES = 5 * 1024 * 1024;

  /** Stands in for a body that was too large to read; compared by identity. */
  private static final byte[] OVERSIZED = new byte[1];

  private static final Logger log = LoggerFactory.getLogger(AlertService.class);

  private final RcaProperties properties;
  private final RcaService rcaService;
  private final GitHubActionsLogFetcher logFetcher;
  private final SlackNotifier slack;
  private TeamsNotifier teams;
  private final ExecutorService executor;
  private final MeterRegistry meterRegistry;
  private final ObjectMapper mapper = new ObjectMapper();
  private final Clock clock;

  /** When each fingerprint last started an analysis. */
  private final Map<String, Instant> recent = new ConcurrentHashMap<>();

  @Autowired
  public AlertService(
      RcaProperties properties,
      RcaService rcaService,
      GitHubActionsLogFetcher logFetcher,
      SlackNotifier slack,
      MeterRegistry meterRegistry) {
    this(properties, rcaService, logFetcher, slack, meterRegistry, newPool(properties));
  }

  AlertService(
      RcaProperties properties,
      RcaService rcaService,
      GitHubActionsLogFetcher logFetcher,
      SlackNotifier slack,
      MeterRegistry meterRegistry,
      ExecutorService executor) {
    this(properties, rcaService, logFetcher, slack, meterRegistry, executor, Clock.systemUTC());
  }

  AlertService(
      RcaProperties properties,
      RcaService rcaService,
      GitHubActionsLogFetcher logFetcher,
      SlackNotifier slack,
      MeterRegistry meterRegistry,
      ExecutorService executor,
      Clock clock) {
    this.clock = clock;
    this.properties = properties;
    this.rcaService = rcaService;
    this.logFetcher = logFetcher;
    this.slack = slack;
    this.meterRegistry = meterRegistry;
    this.executor = executor;
  }

  /**
   * Sets where results are also posted to Microsoft Teams; without it they go to Slack only.
   *
   * @param teams the Teams notifier, which posts nothing until {@code TEAMS_WEBHOOK_URL} is set
   */
  @Autowired(required = false)
  public void setTeams(TeamsNotifier teams) {
    this.teams = teams;
  }

  /**
   * Handles a GitHub webhook delivery.
   *
   * @param eventType the {@code X-GitHub-Event} header
   * @param signature the {@code X-Hub-Signature-256} header
   * @param body the raw body
   * @return the answer for GitHub
   */
  public WebhookResult handleGitHub(String eventType, String signature, byte[] body) {
    String secret = properties.getAlerts().getGithub().getSecret();
    Optional<WebhookResult> rejected = checkDelivery(GitHubWorkflowRunParser.SOURCE, secret, body);
    if (rejected.isPresent()) return rejected.get();
    if (!WebhookSignatures.verifyGitHub(secret, body, signature)) {
      return count(GitHubWorkflowRunParser.SOURCE, "bad_signature", badSignature());
    }
    if ("ping".equals(eventType)) {
      return count(
          GitHubWorkflowRunParser.SOURCE,
          "ping",
          new WebhookResult(200, java.util.Map.of("status", "pong")));
    }
    if (!"workflow_run".equals(eventType)) {
      return count(
          GitHubWorkflowRunParser.SOURCE,
          "ignored",
          WebhookResult.ignored("Only workflow_run events start an analysis"));
    }
    Optional<JsonNode> payload = readJson(body);
    if (payload.isEmpty()) return count(GitHubWorkflowRunParser.SOURCE, "bad_json", badJson());
    return GitHubWorkflowRunParser.parse(payload.get())
        .map(this::submit)
        .orElseGet(
            () ->
                count(
                    GitHubWorkflowRunParser.SOURCE,
                    "ignored",
                    WebhookResult.ignored("Not a failed, completed workflow run")));
  }

  /**
   * Handles a Sentry integration webhook delivery.
   *
   * @param resource the {@code Sentry-Hook-Resource} header
   * @param signature the {@code Sentry-Hook-Signature} header
   * @param body the raw body
   * @return the answer for Sentry
   */
  public WebhookResult handleSentry(String resource, String signature, byte[] body) {
    var sentry = properties.getAlerts().getSentry();
    Optional<WebhookResult> rejected =
        checkDelivery(SentryAlertParser.SOURCE, sentry.getSecret(), body);
    if (rejected.isPresent()) return rejected.get();
    if (!WebhookSignatures.verifySentry(sentry.getSecret(), body, signature)) {
      return count(SentryAlertParser.SOURCE, "bad_signature", badSignature());
    }
    Optional<JsonNode> payload = readJson(body);
    if (payload.isEmpty()) return count(SentryAlertParser.SOURCE, "bad_json", badJson());
    String repo = blankToNull(sentry.getRepoUrl());
    if (repo == null) repo = blankToNull(properties.getGit().getRepoUrl());
    String branch = blankToNull(sentry.getBranch());
    return SentryAlertParser.parse(resource, payload.get(), repo, branch)
        .map(this::submit)
        .orElseGet(
            () ->
                count(
                    SentryAlertParser.SOURCE,
                    "ignored",
                    WebhookResult.ignored("Only alert rules and new issues start an analysis")));
  }

  /**
   * Handles a CircleCI webhook delivery. Only {@code workflow-completed} events for failed or
   * errored workflows start an analysis.
   *
   * @param eventType the {@code circleci-event-type} header
   * @param signature the {@code circleci-signature} header
   * @param body the raw body
   * @return the answer for CircleCI
   */
  public WebhookResult handleCircleCi(String eventType, String signature, byte[] body) {
    var circleci = properties.getAlerts().getCircleci();
    Optional<WebhookResult> rejected =
        checkDelivery(CircleCiWorkflowParser.SOURCE, circleci.getSecret(), body);
    if (rejected.isPresent()) return rejected.get();
    if (!WebhookSignatures.verifyCircleCi(circleci.getSecret(), body, signature)) {
      return count(CircleCiWorkflowParser.SOURCE, "bad_signature", badSignature());
    }
    if ("ping".equals(eventType)) {
      return count(
          CircleCiWorkflowParser.SOURCE, "ping", new WebhookResult(200, Map.of("status", "pong")));
    }
    if (eventType != null && !CircleCiWorkflowParser.WORKFLOW_COMPLETED.equals(eventType)) {
      return count(
          CircleCiWorkflowParser.SOURCE,
          "ignored",
          WebhookResult.ignored("Only workflow-completed events start an analysis"));
    }
    Optional<JsonNode> payload = readJson(body);
    if (payload.isEmpty()) return count(CircleCiWorkflowParser.SOURCE, "bad_json", badJson());
    String override = blankToNull(circleci.getRepoUrl());
    String fallback = blankToNull(properties.getGit().getRepoUrl());
    return CircleCiWorkflowParser.parse(payload.get(), override, fallback)
        .map(this::submit)
        .orElseGet(
            () ->
                count(
                    CircleCiWorkflowParser.SOURCE,
                    "ignored",
                    WebhookResult.ignored("Only failed or errored workflows start an analysis")));
  }

  /**
   * Handles a Prometheus Alertmanager webhook delivery.
   *
   * @param authorization the {@code Authorization} header
   * @param body the raw body
   * @return the answer for Alertmanager
   */
  public WebhookResult handleAlertmanager(String authorization, byte[] body) {
    var alertmanager = properties.getAlerts().getAlertmanager();
    Optional<WebhookResult> rejected =
        checkDelivery(AlertmanagerParser.SOURCE, alertmanager.getToken(), body);
    if (rejected.isPresent()) return rejected.get();
    if (!WebhookSignatures.verifyBearer(alertmanager.getToken(), authorization)) {
      return count(
          AlertmanagerParser.SOURCE,
          "bad_token",
          WebhookResult.error(401, "BadToken", "Bearer token does not match"));
    }
    Optional<JsonNode> payload = readJson(body);
    if (payload.isEmpty()) return count(AlertmanagerParser.SOURCE, "bad_json", badJson());
    String repo = blankToNull(alertmanager.getRepoUrl());
    if (repo == null) repo = blankToNull(properties.getGit().getRepoUrl());
    String branch = blankToNull(alertmanager.getBranch());
    return AlertmanagerParser.parse(payload.get(), repo, branch)
        .map(this::submit)
        .orElseGet(
            () ->
                count(
                    AlertmanagerParser.SOURCE,
                    "ignored",
                    WebhookResult.ignored("Only firing alert groups start an analysis")));
  }

  /**
   * Handles a Jenkins Notification plugin delivery. Only failed or unstable builds that have
   * finished start an analysis.
   *
   * <p>The plugin can't add headers, so the token may come as {@code ?token=} on the URL; an {@code
   * Authorization: Bearer} or {@code X-Jenkins-Token} header works too, for a proxy or a script.
   *
   * @param authorization the {@code Authorization} header
   * @param tokenHeader the {@code X-Jenkins-Token} header
   * @param tokenParam the {@code token} query parameter
   * @param body the raw body
   * @return the answer for Jenkins
   */
  public WebhookResult handleJenkins(
      String authorization, String tokenHeader, String tokenParam, byte[] body) {
    var jenkins = properties.getAlerts().getJenkins();
    String token = jenkins.getToken();
    Optional<WebhookResult> rejected = checkDelivery(JenkinsBuildParser.SOURCE, token, body);
    if (rejected.isPresent()) return rejected.get();
    if (!WebhookSignatures.verifyBearer(token, authorization)
        && !WebhookSignatures.verifyToken(token, tokenHeader)
        && !WebhookSignatures.verifyToken(token, tokenParam)) {
      return count(
          JenkinsBuildParser.SOURCE,
          "bad_token",
          WebhookResult.error(401, "BadToken", "Token does not match"));
    }
    Optional<JsonNode> payload = readJson(body);
    if (payload.isEmpty()) return count(JenkinsBuildParser.SOURCE, "bad_json", badJson());
    String override = blankToNull(jenkins.getRepoUrl());
    String fallback = blankToNull(properties.getGit().getRepoUrl());
    return JenkinsBuildParser.parse(payload.get(), override, fallback, clock.instant())
        .map(this::submit)
        .orElseGet(
            () ->
                count(
                    JenkinsBuildParser.SOURCE,
                    "ignored",
                    WebhookResult.ignored("Only failed or unstable builds start an analysis")));
  }

  /**
   * Handles a PagerDuty v3 webhook delivery.
   *
   * @param signature the {@code X-PagerDuty-Signature} header
   * @param body the raw body
   * @return the answer for PagerDuty
   */
  public WebhookResult handlePagerDuty(String signature, byte[] body) {
    var pagerduty = properties.getAlerts().getPagerduty();
    Optional<WebhookResult> rejected =
        checkDelivery(PagerDutyParser.SOURCE, pagerduty.getSecret(), body);
    if (rejected.isPresent()) return rejected.get();
    if (!WebhookSignatures.verifyPagerDuty(pagerduty.getSecret(), body, signature)) {
      return count(PagerDutyParser.SOURCE, "bad_signature", badSignature());
    }
    Optional<JsonNode> payload = readJson(body);
    if (payload.isEmpty()) return count(PagerDutyParser.SOURCE, "bad_json", badJson());
    if (PagerDutyParser.isPing(payload.get())) {
      return count(
          PagerDutyParser.SOURCE, "ping", new WebhookResult(200, Map.of("status", "pong")));
    }
    String repo = blankToNull(pagerduty.getRepoUrl());
    if (repo == null) repo = blankToNull(properties.getGit().getRepoUrl());
    String branch = blankToNull(pagerduty.getBranch());
    return PagerDutyParser.parse(payload.get(), repo, branch)
        .map(this::submit)
        .orElseGet(
            () ->
                count(
                    PagerDutyParser.SOURCE,
                    "ignored",
                    WebhookResult.ignored(
                        "Only triggered and reopened incidents start an analysis")));
  }

  /**
   * Handles a GitLab webhook delivery. Only pipeline events for failed pipelines start an analysis.
   *
   * @param eventType the {@code X-Gitlab-Event} header
   * @param token the {@code X-Gitlab-Token} header
   * @param body the raw body
   * @return the answer for GitLab
   */
  public WebhookResult handleGitLab(String eventType, String token, byte[] body) {
    var gitlab = properties.getAlerts().getGitlab();
    Optional<WebhookResult> rejected =
        checkDelivery(GitLabPipelineParser.SOURCE, gitlab.getToken(), body);
    if (rejected.isPresent()) return rejected.get();
    if (!WebhookSignatures.verifyToken(gitlab.getToken(), token)) {
      return count(
          GitLabPipelineParser.SOURCE,
          "bad_token",
          WebhookResult.error(401, "BadToken", "X-Gitlab-Token does not match"));
    }
    if (!"Pipeline Hook".equals(eventType)) {
      return count(
          GitLabPipelineParser.SOURCE,
          "ignored",
          WebhookResult.ignored("Only pipeline events start an analysis"));
    }
    Optional<JsonNode> payload = readJson(body);
    if (payload.isEmpty()) return count(GitLabPipelineParser.SOURCE, "bad_json", badJson());
    String override = blankToNull(gitlab.getRepoUrl());
    String fallback = blankToNull(properties.getGit().getRepoUrl());
    return GitLabPipelineParser.parse(payload.get(), override, fallback)
        .map(this::submit)
        .orElseGet(
            () ->
                count(
                    GitLabPipelineParser.SOURCE,
                    "ignored",
                    WebhookResult.ignored("Only failed pipelines start an analysis")));
  }

  /**
   * Handles a generic JSON alert. The sender proves it knows the secret either by signing the body
   * ({@code X-RCA-Signature: sha256=<hex>}) or by sending it as a bearer token.
   *
   * @param signature the {@code X-RCA-Signature} header
   * @param authorization the {@code Authorization} header
   * @param body the raw body
   * @return the answer for the sender
   */
  public WebhookResult handleGeneric(String signature, String authorization, byte[] body) {
    var generic = properties.getAlerts().getGeneric();
    Optional<WebhookResult> rejected =
        checkDelivery(GenericAlertParser.SOURCE, generic.getSecret(), body);
    if (rejected.isPresent()) return rejected.get();
    boolean signed = WebhookSignatures.verifyGitHub(generic.getSecret(), body, signature);
    if (!signed && !WebhookSignatures.verifyBearer(generic.getSecret(), authorization)) {
      return count(GenericAlertParser.SOURCE, "bad_signature", badSignature());
    }
    Optional<JsonNode> payload = readJson(body);
    if (payload.isEmpty()) return count(GenericAlertParser.SOURCE, "bad_json", badJson());
    String repo = blankToNull(generic.getRepoUrl());
    if (repo == null) repo = blankToNull(properties.getGit().getRepoUrl());
    String branch = blankToNull(generic.getBranch());
    return GenericAlertParser.parse(payload.get(), repo, branch)
        .map(this::submit)
        .orElseGet(
            () ->
                count(
                    GenericAlertParser.SOURCE,
                    "bad_request",
                    WebhookResult.error(400, "MissingTitle", "The alert needs a title")));
  }

  /**
   * Handles an Opsgenie webhook integration delivery, authorized with a bearer token that the
   * integration sends as a custom header.
   *
   * @param authorization the {@code Authorization} header
   * @param body the raw body
   * @return the answer for Opsgenie
   */
  public WebhookResult handleOpsgenie(String authorization, byte[] body) {
    var opsgenie = properties.getAlerts().getOpsgenie();
    Optional<WebhookResult> rejected =
        checkDelivery(OpsgenieParser.SOURCE, opsgenie.getToken(), body);
    if (rejected.isPresent()) return rejected.get();
    if (!WebhookSignatures.verifyBearer(opsgenie.getToken(), authorization)) {
      return count(
          OpsgenieParser.SOURCE,
          "bad_token",
          WebhookResult.error(401, "BadToken", "Bearer token does not match"));
    }
    Optional<JsonNode> payload = readJson(body);
    if (payload.isEmpty()) return count(OpsgenieParser.SOURCE, "bad_json", badJson());
    String repo = blankToNull(opsgenie.getRepoUrl());
    if (repo == null) repo = blankToNull(properties.getGit().getRepoUrl());
    String branch = blankToNull(opsgenie.getBranch());
    return OpsgenieParser.parse(payload.get(), repo, branch)
        .map(this::submit)
        .orElseGet(
            () ->
                count(
                    OpsgenieParser.SOURCE,
                    "ignored",
                    WebhookResult.ignored("Only newly created alerts start an analysis")));
  }

  /** Answers a GitHub delivery whose body was over {@link #MAX_BODY_BYTES} and not read. */
  public WebhookResult rejectOversizedGitHub() {
    return rejectOversized(
        GitHubWorkflowRunParser.SOURCE, properties.getAlerts().getGithub().getSecret());
  }

  /** Answers a Jenkins delivery whose body was over {@link #MAX_BODY_BYTES} and not read. */
  public WebhookResult rejectOversizedJenkins() {
    return rejectOversized(
        JenkinsBuildParser.SOURCE, properties.getAlerts().getJenkins().getToken());
  }

  /** Answers a Sentry delivery whose body was over {@link #MAX_BODY_BYTES} and not read. */
  public WebhookResult rejectOversizedSentry() {
    return rejectOversized(
        SentryAlertParser.SOURCE, properties.getAlerts().getSentry().getSecret());
  }

  /** Answers a CircleCI delivery whose body was over {@link #MAX_BODY_BYTES} and not read. */
  public WebhookResult rejectOversizedCircleCi() {
    return rejectOversized(
        CircleCiWorkflowParser.SOURCE, properties.getAlerts().getCircleci().getSecret());
  }

  /** Answers an Alertmanager delivery whose body was over {@link #MAX_BODY_BYTES} and not read. */
  public WebhookResult rejectOversizedAlertmanager() {
    return rejectOversized(
        AlertmanagerParser.SOURCE, properties.getAlerts().getAlertmanager().getToken());
  }

  /** Answers a PagerDuty delivery whose body was over {@link #MAX_BODY_BYTES} and not read. */
  public WebhookResult rejectOversizedPagerDuty() {
    return rejectOversized(
        PagerDutyParser.SOURCE, properties.getAlerts().getPagerduty().getSecret());
  }

  /** Answers a GitLab delivery whose body was over {@link #MAX_BODY_BYTES} and not read. */
  public WebhookResult rejectOversizedGitLab() {
    return rejectOversized(
        GitLabPipelineParser.SOURCE, properties.getAlerts().getGitlab().getToken());
  }

  /** Answers a generic delivery whose body was over {@link #MAX_BODY_BYTES} and not read. */
  public WebhookResult rejectOversizedGeneric() {
    return rejectOversized(
        GenericAlertParser.SOURCE, properties.getAlerts().getGeneric().getSecret());
  }

  /** Answers an Opsgenie delivery whose body was over {@link #MAX_BODY_BYTES} and not read. */
  public WebhookResult rejectOversizedOpsgenie() {
    return rejectOversized(OpsgenieParser.SOURCE, properties.getAlerts().getOpsgenie().getToken());
  }

  private WebhookResult rejectOversized(String source, String secret) {
    return checkDelivery(source, secret, OVERSIZED).orElseThrow();
  }

  private Optional<WebhookResult> checkDelivery(String source, String secret, byte[] body) {
    if (secret == null || secret.isBlank()) {
      return Optional.of(
          count(
              source,
              "disabled",
              WebhookResult.error(404, "WebhookDisabled", "This webhook is not enabled")));
    }
    if (body == null || body.length == 0) {
      return Optional.of(
          count(source, "empty", WebhookResult.error(400, "EmptyBody", "Request body is empty")));
    }
    if (body == OVERSIZED || body.length > MAX_BODY_BYTES) {
      return Optional.of(
          count(
              source,
              "too_large",
              WebhookResult.error(413, "PayloadTooLarge", "Request body is too large")));
    }
    return Optional.empty();
  }

  private WebhookResult submit(AlertEvent event) {
    Instant now = clock.instant();
    Optional<Instant> earlier = claim(event.fingerprint(), now);
    if (earlier.isPresent()) {
      log.info("Skipped repeat {} alert: {}", event.source(), event.issueDescription());
      return count(
          event.source(),
          "duplicate",
          new WebhookResult(
              200,
              Map.of(
                  "status",
                  "duplicate",
                  "reason",
                  "The same alert started an analysis at " + earlier.get() + "; skipped")));
    }
    try {
      executor.execute(() -> process(event, now));
    } catch (RejectedExecutionException e) {
      release(event.fingerprint(), now);
      log.warn("Alert queue is full; rejecting {} alert", event.source());
      return count(
          event.source(),
          "queue_full",
          WebhookResult.error(503, "Busy", "Too many alerts in progress; retry later"));
    }
    log.info("Queued {} alert: {}", event.source(), event.issueDescription());
    return count(event.source(), "accepted", WebhookResult.accepted(event.source()));
  }

  /**
   * Records that this alert starts an analysis now, unless it already started one within the
   * window.
   *
   * @return when the earlier analysis started, if this alert is a repeat
   */
  private Optional<Instant> claim(String fingerprint, Instant now) {
    Duration window = properties.getAlerts().getDedupWindow();
    if (fingerprint == null || window == null || window.isZero() || window.isNegative()) {
      return Optional.empty();
    }
    Instant cutoff = now.minus(window);
    recent.values().removeIf(started -> !started.isAfter(cutoff));
    Instant[] earlier = new Instant[1];
    recent.compute(
        fingerprint,
        (key, started) -> {
          if (started != null && started.isAfter(cutoff)) {
            earlier[0] = started;
            return started;
          }
          return now;
        });
    return Optional.ofNullable(earlier[0]);
  }

  /** Lets the next copy of this alert through, because this one did not finish an analysis. */
  private void release(String fingerprint, Instant started) {
    if (fingerprint != null && started != null) recent.remove(fingerprint, started);
  }

  private void process(AlertEvent event, Instant started) {
    try {
      String extraLogs =
          event.workflowRun() == null ? null : logFetcher.fetchFailedJobLogs(event.workflowRun());
      RcaResponse result = rcaService.analyze(event.toRequest(extraLogs), event.source());
      log.info("Alert analysis {} finished for {}", result.analysisId(), event.source());
      slack.notifyResult(event, result);
      if (teams != null) teams.notifyResult(event, result);
    } catch (RuntimeException e) {
      release(event.fingerprint(), started);
      log.error("Alert analysis failed for {}", event.source(), e);
      String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
      slack.notifyFailure(event, reason);
      if (teams != null) teams.notifyFailure(event, reason);
    }
  }

  private Optional<JsonNode> readJson(byte[] body) {
    try {
      JsonNode node = mapper.readTree(body);
      return node != null && node.isObject() ? Optional.of(node) : Optional.empty();
    } catch (IOException e) {
      return Optional.empty();
    }
  }

  private WebhookResult count(String source, String outcome, WebhookResult result) {
    meterRegistry.counter("rca.alerts.received", "source", source, "outcome", outcome).increment();
    return result;
  }

  private static WebhookResult badSignature() {
    return WebhookResult.error(401, "BadSignature", "Signature does not match");
  }

  private static WebhookResult badJson() {
    return WebhookResult.error(400, "MalformedJson", "Malformed JSON request body");
  }

  private static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s;
  }

  private static ExecutorService newPool(RcaProperties properties) {
    int workers = Math.max(1, properties.getAlerts().getWorkers());
    int capacity = Math.max(1, properties.getAlerts().getQueueCapacity());
    AtomicInteger n = new AtomicInteger();
    return new ThreadPoolExecutor(
        workers,
        workers,
        0L,
        TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(capacity),
        r -> {
          Thread t = new Thread(r, "rca-alert-" + n.incrementAndGet());
          t.setDaemon(true);
          return t;
        },
        new ThreadPoolExecutor.AbortPolicy());
  }

  /**
   * How busy the alert queue is right now.
   *
   * @param queued alerts waiting for a worker
   * @param running analyses running now
   * @param capacity most alerts that can wait; past this the webhooks answer 503
   * @param workers analyses that can run at once
   */
  public record QueueStatus(int queued, int running, int capacity, int workers) {}

  /** Returns how many alerts are waiting and running, for the status page. */
  public QueueStatus queueStatus() {
    int capacity = Math.max(1, properties.getAlerts().getQueueCapacity());
    int workers = Math.max(1, properties.getAlerts().getWorkers());
    if (executor instanceof ThreadPoolExecutor pool) {
      int waiting = pool.getQueue().size();
      int room = pool.getQueue().remainingCapacity();
      return new QueueStatus(
          waiting, pool.getActiveCount(), waiting + room, pool.getMaximumPoolSize());
    }
    return new QueueStatus(0, 0, capacity, workers);
  }

  /** Stops taking new alerts and gives running analyses a short time to finish. */
  @PreDestroy
  public void shutdown() {
    executor.shutdown();
    try {
      if (!executor.awaitTermination(10, TimeUnit.SECONDS)) executor.shutdownNow();
    } catch (InterruptedException e) {
      executor.shutdownNow();
      Thread.currentThread().interrupt();
    }
  }
}
