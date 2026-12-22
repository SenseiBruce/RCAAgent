package com.rca.agent.status;

import java.util.List;
import java.util.Map;

/**
 * What this service is set up to do and whether it can do it, for {@code GET /api/v1/rca/status}.
 * Holds no secret, URL or path: only names, counts and whether each setting is set.
 *
 * @param ready {@code true} when nothing in {@code problems} stops analyses from working
 * @param problems settings that make analyses fail, in plain words
 * @param warnings settings that work but probably aren't what was meant
 * @param llm the LLM provider in use
 * @param history where analyses are saved
 * @param alerts alert webhooks and how busy their queue is
 * @param notifications where alert results are posted, by name, and whether each is set
 * @param git repository settings
 * @param evalEnabled whether the evaluation API is on
 */
public record SetupStatus(
    boolean ready,
    List<String> problems,
    List<String> warnings,
    Llm llm,
    History history,
    Alerts alerts,
    Map<String, Boolean> notifications,
    Git git,
    boolean evalEnabled) {

  /**
   * The LLM provider in use.
   *
   * @param provider {@code LLM_PROVIDER}, such as {@code openrouter}
   * @param model the model asked for, or {@code null} when the provider has none
   * @param keySet whether its API key is set, or {@code null} when it doesn't use one (Bedrock
   *     signs in with AWS credentials; the fake provider needs nothing)
   */
  public record Llm(String provider, String model, Boolean keySet) {}

  /**
   * Where analyses are saved.
   *
   * @param enabled whether analyses are saved at all
   * @param storage {@code disk} when {@code RCA_HISTORY_DIR} is set, else {@code memory}
   * @param writable whether the directory can be written, or {@code null} without one
   * @param entries analyses held now
   * @param maxEntries most analyses kept
   */
  public record History(
      boolean enabled, String storage, Boolean writable, int entries, int maxEntries) {}

  /**
   * Alert webhooks and their queue.
   *
   * @param webhooks each webhook by name, and whether its secret or token is set (it is off until
   *     then)
   * @param queued alerts waiting for a worker
   * @param running analyses from alerts running now
   * @param queueCapacity most alerts that can wait
   * @param workers alert analyses that can run at once
   */
  public record Alerts(
      Map<String, Boolean> webhooks, int queued, int running, int queueCapacity, int workers) {}

  /**
   * Repository settings.
   *
   * @param defaultRepoSet whether {@code GIT_REPO_URL} is set, for analyses and alerts that name no
   *     repository
   * @param githubTokenSet whether {@code GITHUB_TOKEN} is set, for fix PRs, postmortem issues and
   *     GitHub Actions logs
   */
  public record Git(boolean defaultRepoSet, boolean githubTokenSet) {}
}
