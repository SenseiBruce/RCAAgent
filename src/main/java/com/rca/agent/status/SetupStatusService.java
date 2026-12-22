package com.rca.agent.status;

import com.rca.agent.alert.AlertService;
import com.rca.agent.config.RcaProperties;
import com.rca.agent.config.RcaProperties.AlertProperties;
import com.rca.agent.history.AnalysisHistoryService;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.springframework.stereotype.Service;

/**
 * Builds the {@link SetupStatus}: what is configured, and the settings that would make analyses
 * fail, such as a missing API key or a history directory that can't be written.
 *
 * <p>Webhooks and notification targets are read from the alert settings: each settings group with a
 * {@code secret} or {@code token} is a webhook, and each one with a {@code webhookUrl} is a place
 * results are posted, so a new webhook shows up here without changes.
 */
@Service
public class SetupStatusService {

  private static final List<String> WEBHOOK_KEYS = List.of("getSecret", "getToken");
  private static final List<String> NOTIFICATION_KEYS = List.of("getWebhookUrl");

  private final RcaProperties properties;
  private final AnalysisHistoryService history;
  private final AlertService alerts;

  public SetupStatusService(
      RcaProperties properties, AnalysisHistoryService history, AlertService alerts) {
    this.properties = properties;
    this.history = history;
    this.alerts = alerts;
  }

  /** Returns the current setup and what is wrong with it. */
  public SetupStatus status() {
    List<String> problems = new ArrayList<>();
    List<String> warnings = new ArrayList<>();
    SetupStatus.Llm llm = llm(problems, warnings);
    SetupStatus.History saved = history(problems, warnings);
    AlertService.QueueStatus queue = alerts.queueStatus();
    if (queue.queued() >= queue.capacity()) {
      warnings.add("The alert queue is full, so alert webhooks answer 503 until it drains.");
    }
    AlertProperties alertSettings = properties.getAlerts();
    SetupStatus.Alerts alertStatus =
        new SetupStatus.Alerts(
            switches(alertSettings, WEBHOOK_KEYS),
            queue.queued(),
            queue.running(),
            queue.capacity(),
            queue.workers());
    SetupStatus.Git git =
        new SetupStatus.Git(
            isSet(properties.getGit().getRepoUrl()), isSet(properties.getGit().getGithubToken()));
    return new SetupStatus(
        problems.isEmpty(),
        List.copyOf(problems),
        List.copyOf(warnings),
        llm,
        saved,
        alertStatus,
        switches(alertSettings, NOTIFICATION_KEYS),
        git,
        properties.getEval().isEnabled());
  }

  private SetupStatus.Llm llm(List<String> problems, List<String> warnings) {
    RcaProperties.LlmProperties settings = properties.getLlm();
    String provider = settings.getProvider() == null ? "" : settings.getProvider().strip();
    provider = provider.toLowerCase(Locale.ROOT);
    switch (provider) {
      case "openrouter" -> {
        boolean keySet = isSet(settings.getOpenrouter().getApiKey());
        if (!keySet) problems.add("OPENROUTER_API_KEY is not set, so every analysis fails.");
        return new SetupStatus.Llm(provider, settings.getOpenrouter().getModel(), keySet);
      }
      case "openai" -> {
        boolean keySet = isSet(settings.getOpenai().getApiKey());
        if (!keySet) problems.add("OPENAI_API_KEY is not set, so every analysis fails.");
        return new SetupStatus.Llm(provider, settings.getOpenai().getModel(), keySet);
      }
      case "bedrock" -> {
        return new SetupStatus.Llm(provider, settings.getBedrock().getModelId(), null);
      }
      case "fake" -> {
        warnings.add("LLM_PROVIDER is fake: answers are canned, not real analyses.");
        return new SetupStatus.Llm(provider, null, null);
      }
      default -> {
        return new SetupStatus.Llm(provider, null, null);
      }
    }
  }

  private SetupStatus.History history(List<String> problems, List<String> warnings) {
    RcaProperties.HistoryProperties settings = properties.getHistory();
    int maxEntries = Math.max(1, settings.getMaxEntries());
    if (!history.isEnabled()) {
      return new SetupStatus.History(false, "off", null, 0, maxEntries);
    }
    if (!isSet(settings.getDir())) {
      warnings.add("RCA_HISTORY_DIR is not set, so saved analyses are lost on restart.");
      return new SetupStatus.History(true, "memory", null, history.size(), maxEntries);
    }
    boolean writable = writable(settings.getDir());
    if (!writable) {
      problems.add("RCA_HISTORY_DIR can't be written, so analyses aren't kept across restarts.");
    }
    return new SetupStatus.History(true, "disk", writable, history.size(), maxEntries);
  }

  /** Whether the directory, or the closest folder above it that exists, can be written. */
  static boolean writable(String dir) {
    Path path;
    try {
      path = Path.of(dir).toAbsolutePath().normalize();
    } catch (InvalidPathException e) {
      return false;
    }
    while (path != null && !Files.exists(path)) path = path.getParent();
    return path != null && Files.isDirectory(path) && Files.isWritable(path);
  }

  /**
   * For each settings group under {@code rca.alerts}, whether one of the given string settings is
   * set, keyed by the group's name, such as {@code github} or {@code slack}.
   */
  static Map<String, Boolean> switches(AlertProperties settings, List<String> keys) {
    Map<String, Boolean> on = new TreeMap<>();
    for (Method group : AlertProperties.class.getMethods()) {
      if (group.getParameterCount() != 0 || !group.getName().startsWith("get")) continue;
      if (group.getReturnType().getEnclosingClass() != RcaProperties.class) continue;
      Object values = call(group, settings).orElse(null);
      if (values == null) continue;
      for (String key : keys) {
        Optional<Method> getter = getter(values, key);
        if (getter.isEmpty()) continue;
        Object value = call(getter.get(), values).orElse(null);
        on.put(groupName(group), value != null && isSet(value.toString()));
        break;
      }
    }
    return on;
  }

  private static String groupName(Method getter) {
    return getter.getName().substring(3).toLowerCase(Locale.ROOT);
  }

  private static Optional<Method> getter(Object target, String name) {
    try {
      Method method = target.getClass().getMethod(name);
      return method.getReturnType() == String.class ? Optional.of(method) : Optional.empty();
    } catch (NoSuchMethodException e) {
      return Optional.empty();
    }
  }

  private static Optional<Object> call(Method method, Object target) {
    try {
      return Optional.ofNullable(method.invoke(target));
    } catch (IllegalAccessException | InvocationTargetException e) {
      return Optional.empty();
    }
  }

  private static boolean isSet(String value) {
    return value != null && !value.isBlank();
  }
}
