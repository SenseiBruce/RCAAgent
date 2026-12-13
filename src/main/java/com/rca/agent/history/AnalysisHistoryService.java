package com.rca.agent.history;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.rca.agent.config.RcaProperties;
import com.rca.agent.config.RcaProperties.HistoryProperties;
import com.rca.agent.model.RcaRequest;
import com.rca.agent.model.RcaResponse;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Keeps past analyses so they can be listed, searched and reopened.
 *
 * <p>Analyses are held in memory, newest last, up to {@code rca.history.max-entries}. When {@code
 * rca.history.dir} is set, each analysis is also written there as {@code <id>.json} and the
 * directory is read back on startup, so history survives restarts. Raw log content is never stored.
 */
@Service
public class AnalysisHistoryService {

  /** Largest page a search returns. */
  public static final int MAX_LIMIT = 100;

  private static final Pattern GITHUB_TOKEN =
      Pattern.compile("\\b(ghp_|gho_|ghs_|ghu_|github_pat_)[A-Za-z0-9_]{8,}\\b");
  private static final Pattern URL_CREDENTIALS = Pattern.compile("(?i)\\b(https?://)[^\\s/@]+@");
  private static final Logger log = LoggerFactory.getLogger(AnalysisHistoryService.class);
  private static final String SUFFIX = ".json";

  private final boolean enabled;
  private final int maxEntries;
  private final Path dir;
  private final Clock clock;
  private final ObjectMapper mapper =
      new ObjectMapper()
          .registerModule(new JavaTimeModule())
          .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
          .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
  private final Map<String, AnalysisRecord> records = new LinkedHashMap<>();

  @Autowired
  public AnalysisHistoryService(RcaProperties properties) {
    this(properties.getHistory(), Clock.systemUTC());
  }

  /**
   * Creates the service from history settings.
   *
   * @param props history settings
   * @param clock clock used to stamp saved analyses
   */
  public AnalysisHistoryService(HistoryProperties props, Clock clock) {
    this.enabled = props.isEnabled();
    this.maxEntries = Math.max(1, props.getMaxEntries());
    this.clock = clock;
    this.dir =
        props.getDir() == null || props.getDir().isBlank()
            ? null
            : Path.of(props.getDir()).toAbsolutePath().normalize();
    if (enabled && dir != null) {
      load();
    }
  }

  /** Returns whether analyses are being saved. */
  public boolean isEnabled() {
    return enabled;
  }

  /**
   * Saves an analysis and returns the response with its new id. When history is disabled the
   * response is returned unchanged.
   *
   * @param request the request that produced the analysis
   * @param response the analysis result
   * @param source what started the analysis
   * @return the response, carrying {@code analysisId} when it was saved
   */
  public RcaResponse save(RcaRequest request, RcaResponse response, String source) {
    if (!enabled || response == null) return response;
    String id = UUID.randomUUID().toString();
    RcaResponse saved = response.withAnalysisId(id);
    AnalysisRecord record =
        new AnalysisRecord(
            id,
            source == null || source.isBlank() ? "api" : source,
            clock.instant(),
            request == null ? null : redact(request.issueDescription()),
            request == null ? null : redact(request.repoPath()),
            request == null ? null : request.branch(),
            saved);
    synchronized (records) {
      records.put(id, record);
      write(record);
      trim();
    }
    log.info("Saved analysis {} from {}", id, record.source());
    return saved;
  }

  /**
   * Masks GitHub tokens and URL credentials so they never reach the history store, which may be
   * written to disk and is readable through the history API.
   */
  static String redact(String text) {
    if (text == null) return null;
    String masked = GITHUB_TOKEN.matcher(text).replaceAll(m -> m.group(1) + "*".repeat(8));
    return URL_CREDENTIALS.matcher(masked).replaceAll("$1***@");
  }

  /**
   * Looks up a saved analysis.
   *
   * @param id the analysis id
   * @return the saved analysis, if known
   */
  public Optional<AnalysisRecord> find(String id) {
    if (id == null) return Optional.empty();
    synchronized (records) {
      return Optional.ofNullable(records.get(id));
    }
  }

  /**
   * Lists saved analyses, newest first.
   *
   * @param query optional text to find in the issue description or root cause (case-insensitive)
   * @param severity optional severity to match (case-insensitive)
   * @param limit page size, clamped to 1..{@value #MAX_LIMIT}
   * @return matching analyses as summaries
   */
  public List<AnalysisSummary> search(String query, String severity, int limit) {
    return search(query, severity, null, limit);
  }

  /**
   * Lists saved analyses, newest first.
   *
   * @param query optional text to find in the issue description or root cause (case-insensitive)
   * @param severity optional severity to match (case-insensitive)
   * @param feedback optional review filter: a verdict such as {@code wrong}, {@code reviewed} for
   *     any review, or {@code none} for analyses nobody has reviewed (case-insensitive)
   * @param limit page size, clamped to 1..{@value #MAX_LIMIT}
   * @return matching analyses as summaries
   * @throws IllegalArgumentException when {@code feedback} is not a known filter
   */
  public List<AnalysisSummary> search(String query, String severity, String feedback, int limit) {
    int size = Math.clamp(limit, 1, MAX_LIMIT);
    String needle = query == null || query.isBlank() ? null : query.toLowerCase(Locale.ROOT);
    Predicate<AnalysisRecord> feedbackFilter = feedbackFilter(feedback);
    List<AnalysisRecord> snapshot;
    synchronized (records) {
      snapshot = new ArrayList<>(records.values());
    }
    return snapshot.reversed().stream()
        .filter(r -> severity == null || severity.isBlank() || matchesSeverity(r, severity))
        .filter(r -> needle == null || matchesText(r, needle))
        .filter(feedbackFilter)
        .limit(size)
        .map(AnalysisSummary::of)
        .toList();
  }

  /**
   * Records a review of a saved analysis, replacing any earlier one.
   *
   * @param id the analysis id
   * @param verdict whether the analysis found the real root cause
   * @param note optional note; GitHub tokens and URL credentials in it are masked
   * @return the updated analysis, or empty when the id is unknown
   * @throws IllegalArgumentException when {@code verdict} is missing
   */
  public Optional<AnalysisRecord> recordFeedback(String id, FeedbackVerdict verdict, String note) {
    if (verdict == null) throw new IllegalArgumentException("verdict is required");
    String cleanNote = note == null || note.isBlank() ? null : redact(note.strip());
    return updateFeedback(id, new AnalysisFeedback(verdict, cleanNote, clock.instant()));
  }

  /**
   * Removes the review of a saved analysis.
   *
   * @param id the analysis id
   * @return the updated analysis, or empty when the id is unknown
   */
  public Optional<AnalysisRecord> clearFeedback(String id) {
    return updateFeedback(id, null);
  }

  /**
   * Counts how saved analyses have been reviewed.
   *
   * @return review counts and accuracy
   */
  public FeedbackStats feedbackStats() {
    int correct = 0;
    int partial = 0;
    int wrong = 0;
    int total;
    synchronized (records) {
      total = records.size();
      for (AnalysisRecord r : records.values()) {
        if (r.feedback() == null || r.feedback().verdict() == null) continue;
        switch (r.feedback().verdict()) {
          case CORRECT -> correct++;
          case PARTIAL -> partial++;
          case WRONG -> wrong++;
        }
      }
    }
    return FeedbackStats.of(total, correct, partial, wrong);
  }

  private Optional<AnalysisRecord> updateFeedback(String id, AnalysisFeedback feedback) {
    if (id == null) return Optional.empty();
    synchronized (records) {
      AnalysisRecord current = records.get(id);
      if (current == null) return Optional.empty();
      AnalysisRecord updated = current.withFeedback(feedback);
      records.put(id, updated);
      write(updated);
      String change = feedback == null ? "removed" : feedback.verdict().name();
      log.info("Analysis {} review {}", id, change);
      return Optional.of(updated);
    }
  }

  private static Predicate<AnalysisRecord> feedbackFilter(String feedback) {
    if (feedback == null || feedback.isBlank()) return r -> true;
    String value = feedback.strip().toLowerCase(Locale.ROOT);
    if (value.equals("none")) return r -> r.feedback() == null;
    if (value.equals("reviewed")) return r -> r.feedback() != null;
    FeedbackVerdict verdict;
    try {
      verdict = FeedbackVerdict.parse(value);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(
          "Unknown feedback filter '" + feedback + "'; use a verdict, reviewed or none", e);
    }
    return r -> r.feedback() != null && r.feedback().verdict() == verdict;
  }

  /** Returns how many analyses are held. */
  public int size() {
    synchronized (records) {
      return records.size();
    }
  }

  private static boolean matchesSeverity(AnalysisRecord r, String severity) {
    return r.result() != null && severity.equalsIgnoreCase(r.result().severity());
  }

  private static boolean matchesText(AnalysisRecord r, String needle) {
    return contains(r.issueDescription(), needle)
        || (r.result() != null && contains(r.result().rootCause(), needle));
  }

  private static boolean contains(String text, String needle) {
    return text != null && text.toLowerCase(Locale.ROOT).contains(needle);
  }

  private void trim() {
    while (records.size() > maxEntries) {
      String oldest = records.keySet().iterator().next();
      records.remove(oldest);
      delete(oldest);
    }
  }

  private void write(AnalysisRecord record) {
    if (dir == null) return;
    try {
      Files.createDirectories(dir);
      Path target = dir.resolve(record.id() + SUFFIX);
      Path tmp = dir.resolve(record.id() + SUFFIX + ".tmp");
      mapper.writeValue(tmp.toFile(), record);
      try {
        Files.move(
            tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException e) {
        // Some filesystems (for example some network mounts) can't move atomically.
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
      }
    } catch (IOException e) {
      // The analysis stays available in memory until restart; only the file copy is missing.
      log.error(
          "Could not write analysis {} to {}; it will not survive a restart: {}",
          record.id(),
          dir,
          e.getMessage());
      try {
        Files.deleteIfExists(dir.resolve(record.id() + SUFFIX + ".tmp"));
      } catch (IOException ignored) {
        // Nothing more to clean up.
      }
    }
  }

  private void delete(String id) {
    if (dir == null) return;
    try {
      Files.deleteIfExists(dir.resolve(id + SUFFIX));
    } catch (IOException e) {
      log.warn("Could not delete analysis {} from {}: {}", id, dir, e.getMessage());
    }
  }

  private void load() {
    if (!Files.isDirectory(dir)) return;
    List<AnalysisRecord> loaded = new ArrayList<>();
    try (Stream<Path> files = Files.list(dir)) {
      files
          .filter(p -> p.getFileName().toString().endsWith(SUFFIX))
          .forEach(
              p -> {
                try {
                  AnalysisRecord r = mapper.readValue(p.toFile(), AnalysisRecord.class);
                  if (r.id() != null && r.createdAt() != null) loaded.add(r);
                } catch (IOException e) {
                  log.warn("Skipping unreadable analysis file {}: {}", p, e.getMessage());
                }
              });
    } catch (IOException e) {
      log.warn("Could not read analysis history from {}: {}", dir, e.getMessage());
      return;
    }
    loaded.sort(Comparator.comparing(AnalysisRecord::createdAt));
    synchronized (records) {
      loaded.forEach(r -> records.put(r.id(), r));
      trim();
    }
    log.info("Loaded {} saved analyses from {}", records.size(), dir);
  }
}
