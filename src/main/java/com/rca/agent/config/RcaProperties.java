package com.rca.agent.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Configuration properties for the RCA Agent.
 *
 * <p>Binds to the {@code rca.*} prefix in application configuration. All values can be overridden
 * via environment variables or {@code .env} file.
 *
 * <pre>
 * rca:
 *   llm:
 *     provider: openrouter
 *   git:
 *     default-branch: main
 *     max-commits: 50
 *   log:
 *     max-file-size-mb: 100
 * </pre>
 */
@Configuration
@ConfigurationProperties(prefix = "rca")
public class RcaProperties {

  private LlmProperties llm = new LlmProperties();
  private AnalysisCacheProperties analysisCache = new AnalysisCacheProperties();
  private GitProperties git = new GitProperties();
  private LogProperties log = new LogProperties();
  private HistoryProperties history = new HistoryProperties();
  private AlertProperties alerts = new AlertProperties();
  private EvalProperties eval = new EvalProperties();
  private RateLimitProperties rateLimit = new RateLimitProperties();

  public LlmProperties getLlm() {
    return llm;
  }

  public void setLlm(LlmProperties llm) {
    this.llm = llm;
  }

  public AnalysisCacheProperties getAnalysisCache() {
    return analysisCache;
  }

  public void setAnalysisCache(AnalysisCacheProperties analysisCache) {
    this.analysisCache = analysisCache;
  }

  public GitProperties getGit() {
    return git;
  }

  public void setGit(GitProperties git) {
    this.git = git;
  }

  public LogProperties getLog() {
    return log;
  }

  public void setLog(LogProperties log) {
    this.log = log;
  }

  public HistoryProperties getHistory() {
    return history;
  }

  public void setHistory(HistoryProperties history) {
    this.history = history;
  }

  public EvalProperties getEval() {
    return eval;
  }

  public void setEval(EvalProperties eval) {
    this.eval = eval;
  }

  public AlertProperties getAlerts() {
    return alerts;
  }

  public void setAlerts(AlertProperties alerts) {
    this.alerts = alerts;
  }

  public RateLimitProperties getRateLimit() {
    return rateLimit;
  }

  public void setRateLimit(RateLimitProperties rateLimit) {
    this.rateLimit = rateLimit;
  }

  public static class LlmProperties {
    private String provider = "openrouter";
    private int maxTokens = 16384;
    private int promptMaxChars = 100_000;
    private BedrockProperties bedrock = new BedrockProperties();
    private OpenAiProperties openai = new OpenAiProperties();
    private OpenRouterProperties openrouter = new OpenRouterProperties();

    public String getProvider() {
      return provider;
    }

    public void setProvider(String provider) {
      this.provider = provider;
    }

    public int getMaxTokens() {
      return maxTokens;
    }

    public void setMaxTokens(int maxTokens) {
      this.maxTokens = maxTokens;
    }

    /**
     * Largest RCA prompt sent to the provider, in characters; longer prompts have their longest
     * sections (logs, code, git history, past incidents) shortened. {@code 0} or less means no
     * limit.
     */
    public int getPromptMaxChars() {
      return promptMaxChars;
    }

    public void setPromptMaxChars(int promptMaxChars) {
      this.promptMaxChars = promptMaxChars;
    }

    public BedrockProperties getBedrock() {
      return bedrock;
    }

    public void setBedrock(BedrockProperties bedrock) {
      this.bedrock = bedrock;
    }

    public OpenAiProperties getOpenai() {
      return openai;
    }

    public void setOpenai(OpenAiProperties openai) {
      this.openai = openai;
    }

    public OpenRouterProperties getOpenrouter() {
      return openrouter;
    }

    public void setOpenrouter(OpenRouterProperties openrouter) {
      this.openrouter = openrouter;
    }
  }

  /**
   * Cache of recent analyses: the same request sent again within {@code ttl} gets the earlier
   * answer without another LLM call. A {@code ttl} of zero turns it off.
   */
  public static class AnalysisCacheProperties {
    private Duration ttl = Duration.ofMinutes(10);
    private int maxEntries = 100;

    public Duration getTtl() {
      return ttl;
    }

    public void setTtl(Duration ttl) {
      this.ttl = ttl;
    }

    public int getMaxEntries() {
      return maxEntries;
    }

    public void setMaxEntries(int maxEntries) {
      this.maxEntries = maxEntries;
    }
  }

  public static class BedrockProperties {
    private String region = "us-east-1";
    private String modelId = "anthropic.claude-3-sonnet-20240229-v1:0";

    public String getRegion() {
      return region;
    }

    public void setRegion(String region) {
      this.region = region;
    }

    public String getModelId() {
      return modelId;
    }

    public void setModelId(String modelId) {
      this.modelId = modelId;
    }
  }

  public static class OpenAiProperties {
    private String apiKey;
    private String model = "gpt-4";
    private String baseUrl = "https://api.openai.com/v1";

    public String getApiKey() {
      return apiKey;
    }

    public void setApiKey(String apiKey) {
      this.apiKey = apiKey;
    }

    public String getModel() {
      return model;
    }

    public void setModel(String model) {
      this.model = model;
    }

    public String getBaseUrl() {
      return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
      this.baseUrl = baseUrl;
    }
  }

  public static class OpenRouterProperties {
    private String apiKey;
    private String model = "anthropic/claude-3.5-sonnet";
    private String baseUrl = "https://openrouter.ai/api/v1";

    public String getApiKey() {
      return apiKey;
    }

    public void setApiKey(String apiKey) {
      this.apiKey = apiKey;
    }

    public String getModel() {
      return model;
    }

    public void setModel(String model) {
      this.model = model;
    }

    public String getBaseUrl() {
      return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
      this.baseUrl = baseUrl;
    }
  }

  public static class GitProperties {
    private String defaultBranch = "main";
    private int maxCommits = 50;
    private String repoUrl;
    private String githubToken;

    public String getDefaultBranch() {
      return defaultBranch;
    }

    public void setDefaultBranch(String defaultBranch) {
      this.defaultBranch = defaultBranch;
    }

    public int getMaxCommits() {
      return maxCommits;
    }

    public void setMaxCommits(int maxCommits) {
      this.maxCommits = maxCommits;
    }

    public String getRepoUrl() {
      return repoUrl;
    }

    public void setRepoUrl(String repoUrl) {
      this.repoUrl = repoUrl;
    }

    public String getGithubToken() {
      return githubToken;
    }

    public void setGithubToken(String githubToken) {
      this.githubToken = githubToken;
    }
  }

  public static class LogProperties {
    private int maxFileSizeMb = 100;
    private boolean redactSecrets = true;

    public int getMaxFileSizeMb() {
      return maxFileSizeMb;
    }

    public void setMaxFileSizeMb(int maxFileSizeMb) {
      this.maxFileSizeMb = maxFileSizeMb;
    }

    /**
     * Whether API keys, tokens, passwords and other secrets in logs, issue descriptions and chat
     * messages are masked before they are sent to the LLM.
     */
    public boolean isRedactSecrets() {
      return redactSecrets;
    }

    public void setRedactSecrets(boolean redactSecrets) {
      this.redactSecrets = redactSecrets;
    }
  }

  /** Settings for the saved-analysis history ({@code rca.history.*}). */
  public static class HistoryProperties {
    private boolean enabled = true;
    private String dir;
    private int maxEntries = 500;
    private Duration maxAge = Duration.ZERO;
    private String deleteToken;
    private boolean pastIncidentsInPrompt = true;

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    /** Directory for one JSON file per analysis; blank keeps history in memory only. */
    public String getDir() {
      return dir;
    }

    public void setDir(String dir) {
      this.dir = dir;
    }

    public int getMaxEntries() {
      return maxEntries;
    }

    public void setMaxEntries(int maxEntries) {
      this.maxEntries = maxEntries;
    }

    /** How long an analysis is kept; zero or negative keeps analyses until the count limit. */
    public Duration getMaxAge() {
      return maxAge;
    }

    public void setMaxAge(Duration maxAge) {
      this.maxAge = maxAge;
    }

    /**
     * Bearer token that {@code DELETE /api/v1/rca/analyses/{id}} requires; while blank, deleting a
     * single analysis over the API is off.
     */
    public String getDeleteToken() {
      return deleteToken;
    }

    public void setDeleteToken(String deleteToken) {
      this.deleteToken = deleteToken;
    }

    /** Whether reviewed past analyses that look similar are added to new analyses' prompts. */
    public boolean isPastIncidentsInPrompt() {
      return pastIncidentsInPrompt;
    }

    public void setPastIncidentsInPrompt(boolean pastIncidentsInPrompt) {
      this.pastIncidentsInPrompt = pastIncidentsInPrompt;
    }
  }

  /** Settings for alert webhooks and Slack posts ({@code rca.alerts.*}). */
  public static class AlertProperties {
    private int workers = 2;
    private int queueCapacity = 20;
    private JenkinsAlertProperties jenkins = new JenkinsAlertProperties();
    private Duration dedupWindow = Duration.ofMinutes(30);
    private GitHubAlertProperties github = new GitHubAlertProperties();
    private SentryAlertProperties sentry = new SentryAlertProperties();
    private CircleCiAlertProperties circleci = new CircleCiAlertProperties();
    private AlertmanagerProperties alertmanager = new AlertmanagerProperties();
    private PagerDutyProperties pagerduty = new PagerDutyProperties();
    private GitLabAlertProperties gitlab = new GitLabAlertProperties();
    private GenericAlertProperties generic = new GenericAlertProperties();
    private OpsgenieProperties opsgenie = new OpsgenieProperties();
    private SlackProperties slack = new SlackProperties();
    private TeamsProperties teams = new TeamsProperties();

    public int getWorkers() {
      return workers;
    }

    public void setWorkers(int workers) {
      this.workers = workers;
    }

    public int getQueueCapacity() {
      return queueCapacity;
    }

    public void setQueueCapacity(int queueCapacity) {
      this.queueCapacity = queueCapacity;
    }

    public JenkinsAlertProperties getJenkins() {
      return jenkins;
    }

    public void setJenkins(JenkinsAlertProperties jenkins) {
      this.jenkins = jenkins;
    }

    /**
     * How long a repeat of an alert that already started an analysis is skipped. Zero or negative
     * turns this off.
     */
    public Duration getDedupWindow() {
      return dedupWindow;
    }

    public void setDedupWindow(Duration dedupWindow) {
      this.dedupWindow = dedupWindow;
    }

    public GitHubAlertProperties getGithub() {
      return github;
    }

    public void setGithub(GitHubAlertProperties github) {
      this.github = github;
    }

    public SentryAlertProperties getSentry() {
      return sentry;
    }

    public void setSentry(SentryAlertProperties sentry) {
      this.sentry = sentry;
    }

    public CircleCiAlertProperties getCircleci() {
      return circleci;
    }

    public void setCircleci(CircleCiAlertProperties circleci) {
      this.circleci = circleci;
    }

    public AlertmanagerProperties getAlertmanager() {
      return alertmanager;
    }

    public void setAlertmanager(AlertmanagerProperties alertmanager) {
      this.alertmanager = alertmanager;
    }

    public PagerDutyProperties getPagerduty() {
      return pagerduty;
    }

    public void setPagerduty(PagerDutyProperties pagerduty) {
      this.pagerduty = pagerduty;
    }

    public GitLabAlertProperties getGitlab() {
      return gitlab;
    }

    public void setGitlab(GitLabAlertProperties gitlab) {
      this.gitlab = gitlab;
    }

    public GenericAlertProperties getGeneric() {
      return generic;
    }

    public void setGeneric(GenericAlertProperties generic) {
      this.generic = generic;
    }

    public OpsgenieProperties getOpsgenie() {
      return opsgenie;
    }

    public void setOpsgenie(OpsgenieProperties opsgenie) {
      this.opsgenie = opsgenie;
    }

    public SlackProperties getSlack() {
      return slack;
    }

    public void setSlack(SlackProperties slack) {
      this.slack = slack;
    }

    public TeamsProperties getTeams() {
      return teams;
    }

    public void setTeams(TeamsProperties teams) {
      this.teams = teams;
    }
  }

  /**
   * Jenkins Notification plugin webhook settings. The webhook is off while {@code token} is blank;
   * Jenkins sends it as {@code ?token=} on the endpoint's URL.
   */
  public static class JenkinsAlertProperties {
    private String token;
    private String repoUrl;

    public String getToken() {
      return token;
    }

    public void setToken(String token) {
      this.token = token;
    }

    /**
     * Repository to analyze for every build, such as a mirror; blank uses the build's own https
     * repository, or {@code rca.git.repo-url} when the build names none.
     */
    public String getRepoUrl() {
      return repoUrl;
    }

    public void setRepoUrl(String repoUrl) {
      this.repoUrl = repoUrl;
    }
  }

  /** GitHub Actions webhook settings. The webhook is off while {@code secret} is blank. */
  public static class GitHubAlertProperties {
    private String secret;
    private String apiUrl = "https://api.github.com";
    private boolean fetchLogs = true;
    private int maxLogLines = 300;

    public String getSecret() {
      return secret;
    }

    public void setSecret(String secret) {
      this.secret = secret;
    }

    public String getApiUrl() {
      return apiUrl;
    }

    public void setApiUrl(String apiUrl) {
      this.apiUrl = apiUrl;
    }

    public boolean isFetchLogs() {
      return fetchLogs;
    }

    public void setFetchLogs(boolean fetchLogs) {
      this.fetchLogs = fetchLogs;
    }

    public int getMaxLogLines() {
      return maxLogLines;
    }

    public void setMaxLogLines(int maxLogLines) {
      this.maxLogLines = maxLogLines;
    }
  }

  /** Sentry webhook settings. The webhook is off while {@code secret} is blank. */
  public static class SentryAlertProperties {
    private String secret;
    private String repoUrl;
    private String branch;

    public String getSecret() {
      return secret;
    }

    public void setSecret(String secret) {
      this.secret = secret;
    }

    /** Repository to analyze for Sentry alerts; falls back to {@code rca.git.repo-url}. */
    public String getRepoUrl() {
      return repoUrl;
    }

    public void setRepoUrl(String repoUrl) {
      this.repoUrl = repoUrl;
    }

    public String getBranch() {
      return branch;
    }

    public void setBranch(String branch) {
      this.branch = branch;
    }
  }

  /**
   * CircleCI webhook settings. The webhook is off while {@code secret} is blank; it is the secret
   * set on the CircleCI project's webhook, which signs each delivery.
   */
  public static class CircleCiAlertProperties {
    private String secret;
    private String repoUrl;

    public String getSecret() {
      return secret;
    }

    public void setSecret(String secret) {
      this.secret = secret;
    }

    /**
     * Repository to analyze for every workflow, such as a mirror; blank uses the pipeline's own
     * repository, or {@code rca.git.repo-url} when the pipeline names no https repository.
     */
    public String getRepoUrl() {
      return repoUrl;
    }

    public void setRepoUrl(String repoUrl) {
      this.repoUrl = repoUrl;
    }
  }

  /**
   * Prometheus Alertmanager webhook settings. The webhook is off while {@code token} is blank;
   * Alertmanager sends it as a bearer token ({@code http_config.authorization.credentials}).
   */
  public static class AlertmanagerProperties {
    private String token;
    private String repoUrl;
    private String branch;

    public String getToken() {
      return token;
    }

    public void setToken(String token) {
      this.token = token;
    }

    /** Repository to analyze for Alertmanager alerts; falls back to {@code rca.git.repo-url}. */
    public String getRepoUrl() {
      return repoUrl;
    }

    public void setRepoUrl(String repoUrl) {
      this.repoUrl = repoUrl;
    }

    public String getBranch() {
      return branch;
    }

    public void setBranch(String branch) {
      this.branch = branch;
    }
  }

  /**
   * PagerDuty v3 webhook settings. The webhook is off while {@code secret} is blank; it is the
   * secret PagerDuty shows when the webhook subscription is created.
   */
  public static class PagerDutyProperties {
    private String secret;
    private String repoUrl;
    private String branch;

    public String getSecret() {
      return secret;
    }

    public void setSecret(String secret) {
      this.secret = secret;
    }

    /** Repository to analyze for PagerDuty incidents; falls back to {@code rca.git.repo-url}. */
    public String getRepoUrl() {
      return repoUrl;
    }

    public void setRepoUrl(String repoUrl) {
      this.repoUrl = repoUrl;
    }

    public String getBranch() {
      return branch;
    }

    public void setBranch(String branch) {
      this.branch = branch;
    }
  }

  /**
   * GitLab pipeline webhook settings. The webhook is off while {@code token} is blank; it is the
   * secret token set on the GitLab webhook, which GitLab sends as {@code X-Gitlab-Token}.
   */
  public static class GitLabAlertProperties {
    private String token;
    private String repoUrl;

    public String getToken() {
      return token;
    }

    public void setToken(String token) {
      this.token = token;
    }

    /**
     * Repository to analyze for every pipeline, such as a mirror; blank uses the pipeline's own
     * project, or {@code rca.git.repo-url} when the project has no https URL.
     */
    public String getRepoUrl() {
      return repoUrl;
    }

    public void setRepoUrl(String repoUrl) {
      this.repoUrl = repoUrl;
    }
  }

  /**
   * Generic JSON alert webhook settings. The webhook is off while {@code secret} is blank; senders
   * sign the body with it or send it as a bearer token.
   */
  public static class GenericAlertProperties {
    private String secret;
    private String repoUrl;
    private String branch;

    public String getSecret() {
      return secret;
    }

    public void setSecret(String secret) {
      this.secret = secret;
    }

    /** Repository to analyze when an alert names none; falls back to {@code rca.git.repo-url}. */
    public String getRepoUrl() {
      return repoUrl;
    }

    public void setRepoUrl(String repoUrl) {
      this.repoUrl = repoUrl;
    }

    public String getBranch() {
      return branch;
    }

    public void setBranch(String branch) {
      this.branch = branch;
    }
  }

  /**
   * Opsgenie webhook integration settings. The webhook is off while {@code token} is blank; add it
   * to the integration as the custom header {@code Authorization: Bearer <token>}.
   */
  public static class OpsgenieProperties {
    private String token;
    private String repoUrl;
    private String branch;

    public String getToken() {
      return token;
    }

    public void setToken(String token) {
      this.token = token;
    }

    /** Repository to analyze for Opsgenie alerts; falls back to {@code rca.git.repo-url}. */
    public String getRepoUrl() {
      return repoUrl;
    }

    public void setRepoUrl(String repoUrl) {
      this.repoUrl = repoUrl;
    }

    public String getBranch() {
      return branch;
    }

    public void setBranch(String branch) {
      this.branch = branch;
    }
  }

  /** Slack incoming webhook. Nothing is posted while {@code webhookUrl} is blank. */
  public static class SlackProperties {
    private String webhookUrl;
    private String publicUrl;
    private String digestCron;
    private String digestZone = "UTC";

    public String getWebhookUrl() {
      return webhookUrl;
    }

    public void setWebhookUrl(String webhookUrl) {
      this.webhookUrl = webhookUrl;
    }

    /**
     * Where people reach this service, such as {@code https://rca.example.com}; when set (https
     * only), Slack posts link to the analysis's postmortem draft.
     */
    public String getPublicUrl() {
      return publicUrl;
    }

    public void setPublicUrl(String publicUrl) {
      this.publicUrl = publicUrl;
    }

    /**
     * When to post the weekly incident digest to Slack, as a Spring cron expression such as {@code
     * 0 0 9 * * MON}; blank posts none.
     */
    public String getDigestCron() {
      return digestCron;
    }

    public void setDigestCron(String digestCron) {
      this.digestCron = digestCron;
    }

    /** Time zone of the digest's schedule and of its days, such as {@code Asia/Kolkata}. */
    public String getDigestZone() {
      return digestZone;
    }

    public void setDigestZone(String digestZone) {
      this.digestZone = digestZone;
    }
  }

  /**
   * Microsoft Teams webhook. Nothing is posted while {@code webhookUrl} is blank; it is the URL of
   * a Teams Workflows webhook ("Post to a channel when a webhook request is received") or an older
   * incoming webhook, https only.
   */
  public static class TeamsProperties {
    private String webhookUrl;

    public String getWebhookUrl() {
      return webhookUrl;
    }

    public void setWebhookUrl(String webhookUrl) {
      this.webhookUrl = webhookUrl;
    }
  }

  /** Settings for the evaluation set of past incidents. */
  public static class EvalProperties {
    private boolean enabled = false;
    private String dir;
    private String resultsDir;
    private double passThreshold = 0.7;

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    public String getDir() {
      return dir;
    }

    public void setDir(String dir) {
      this.dir = dir;
    }

    /** Directory for one JSON file per evaluation run; blank keeps runs in memory only. */
    public String getResultsDir() {
      return resultsDir;
    }

    public void setResultsDir(String resultsDir) {
      this.resultsDir = resultsDir;
    }

    public double getPassThreshold() {
      return passThreshold;
    }

    public void setPassThreshold(double passThreshold) {
      this.passThreshold = passThreshold;
    }
  }

  /**
   * Limits on the requests that call the LLM ({@code rca.rate-limit.*}): analyze, chat, auto-fix
   * and GitHub run analysis, counted per client.
   */
  public static class RateLimitProperties {
    private int requestsPerMinute = 0;
    private boolean trustForwardedFor = false;

    /** Requests one client may make per minute; zero or less turns the limit off. */
    public int getRequestsPerMinute() {
      return requestsPerMinute;
    }

    public void setRequestsPerMinute(int requestsPerMinute) {
      this.requestsPerMinute = requestsPerMinute;
    }

    /**
     * Whether the client is the last address in {@code X-Forwarded-For}, as when the service runs
     * behind one load balancer; otherwise it is the connection's address.
     */
    public boolean isTrustForwardedFor() {
      return trustForwardedFor;
    }

    public void setTrustForwardedFor(boolean trustForwardedFor) {
      this.trustForwardedFor = trustForwardedFor;
    }
  }
}
