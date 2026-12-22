package com.rca.agent.history;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.rca.agent.analyzer.log.SecretRedactor;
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
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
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
 * rca.history.max-age} is set, older analyses are dropped too. When {@code rca.history.dir} is set,
 * each analysis is also written there as {@code <id>.json} and the directory is read back on
 * startup, so history survives restarts. Raw log content is never stored, and secrets in what is
 * stored are masked.
 */
@Service
public class AnalysisHistoryService {

  /** Largest page a search returns. */
  public static final int MAX_LIMIT = 100;

  /** Most analyses in one export. */
  public static final int MAX_EXPORT = 10_000;

  /** Longest look-back of an export, in days. */
  static final int MAX_EXPORT_DAYS = 3650;

  /** Most similar analyses returned for one analysis. */
  public static final int MAX_SIMILAR = 20;

  /** Lowest score at which a past analysis counts as similar. */
  public static final double MIN_SIMILARITY = 0.1;

  /** Lowest score at which a reviewed past analysis is added to a new analysis's prompt. */
  public static final double PROMPT_MIN_SIMILARITY = 0.2;

  /** Most reviewed past analyses added to a new analysis's prompt. */
  public static final int PROMPT_MAX_INCIDENTS = 3;

  private static final int PROMPT_TEXT_LENGTH = 400;
  private static final String PAST_INCIDENTS_HEADER =
      "PAST INCIDENTS REVIEWED BY THE TEAM (they look similar to this issue; use them as hints and"
          + " check them against the evidence above, do not copy them):\n";

  private static final Pattern GITHUB_TOKEN =
      Pattern.compile("\\b(ghp_|gho_|ghs_|ghu_|github_pat_)[A-Za-z0-9_]{8,}\\b");
  private static final Pattern URL_CREDENTIALS = Pattern.compile("(?i)\\b(https?://)[^\\s/@]+@");
  private static final Logger log = LoggerFactory.getLogger(AnalysisHistoryService.class);
  private static final String SUFFIX = ".json";

  private final boolean enabled;
  private final boolean redactSecrets;
  private final boolean pastIncidentsInPrompt;
  private final int maxEntries;
  private final Duration maxAge;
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
    this(properties.getHistory(), Clock.systemUTC(), properties.getLog().isRedactSecrets());
  }

  /**
   * Creates the service from history settings, masking every kind of secret that {@link
   * SecretRedactor} knows.
   *
   * @param props history settings
   * @param clock clock used to stamp saved analyses
   */
  public AnalysisHistoryService(HistoryProperties props, Clock clock) {
    this(props, clock, true);
  }

  /**
   * Creates the service from history settings.
   *
   * @param props history settings
   * @param clock clock used to stamp saved analyses
   * @param redactSecrets whether API keys, passwords and other secrets are masked before saving
   *     ({@code RCA_REDACT_SECRETS}); GitHub tokens and URL credentials are masked either way
   */
  public AnalysisHistoryService(HistoryProperties props, Clock clock, boolean redactSecrets) {
    this.enabled = props.isEnabled();
    this.redactSecrets = redactSecrets;
    this.pastIncidentsInPrompt = props.isPastIncidentsInPrompt();
    this.maxEntries = Math.max(1, props.getMaxEntries());
    Duration age = props.getMaxAge();
    this.maxAge = age == null || age.isNegative() || age.isZero() ? null : age;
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
   * response is returned unchanged. The saved copy has secrets masked in the issue description,
   * repository, root cause, evidence and recommendations; the returned response is not masked.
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
            request == null ? null : mask(request.issueDescription()),
            request == null ? null : mask(request.repoPath()),
            request == null ? null : request.branch(),
            maskResult(saved));
    synchronized (records) {
      records.put(id, record);
      write(record);
      trim();
      dropExpired();
    }
    log.info("Saved analysis {} from {}", id, record.source());
    return saved;
  }

  /**
   * Masks secrets so they never reach the history store, which may be written to disk and is
   * readable through the history API: API keys, tokens, passwords, JWTs, private keys and URL
   * credentials, as {@code [REDACTED:<kind>]}, like the text sent to the LLM. With {@code
   * RCA_REDACT_SECRETS=false} only GitHub tokens and URL credentials are masked, as {@link
   * #redact(String)} does.
   *
   * @param text the text, may be {@code null}
   * @return the masked text
   */
  String mask(String text) {
    if (text == null || !redactSecrets) return redact(text);
    String masked = SecretRedactor.redact(text).text();
    // Short GitHub tokens that SecretRedactor leaves alone
    return GITHUB_TOKEN.matcher(masked).replaceAll(m -> m.group(1) + "*".repeat(8));
  }

  /**
   * Masks the free text of an analysis result before it is saved. Code snippets and commits are
   * kept as they are: they come from the repository, and the {@code key=value} rule would mangle
   * code.
   */
  private RcaResponse maskResult(RcaResponse result) {
    return new RcaResponse(
        mask(result.rootCause()),
        result.severity(),
        maskAll(result.evidenceFromLogs()),
        result.codeSnippets(),
        result.relatedCommits(),
        maskAll(result.recommendations()),
        result.analyzedAt(),
        result.analysisId(),
        result.suspectCommits());
  }

  private List<String> maskAll(List<String> texts) {
    return texts == null ? null : texts.stream().map(this::mask).toList();
  }

  /** Masks GitHub tokens and URL credentials. */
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
   * Deletes a saved analysis, including its file when history is kept on disk.
   *
   * @param id the analysis id
   * @return whether an analysis with that id was deleted
   */
  public boolean remove(String id) {
    if (id == null) return false;
    synchronized (records) {
      if (records.remove(id) == null) return false;
      delete(id);
    }
    log.info("Deleted analysis {}", id);
    return true;
  }

  /**
   * Deletes analyses older than {@code rca.history.max-age}. Does nothing when no age is set.
   *
   * @return how many analyses were deleted
   */
  public int pruneExpired() {
    int removed;
    synchronized (records) {
      removed = dropExpired();
    }
    if (removed > 0) log.info("Deleted {} analyses older than {}", removed, maxAge);
    return removed;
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
    return search(AnalysisFilter.of(query, severity, feedback), limit);
  }

  /**
   * Lists saved analyses that match a filter, newest first.
   *
   * @param filter which analyses to list; text, severity, review, source, repository and commit
   * @param limit page size, clamped to 1..{@value #MAX_LIMIT}
   * @return matching analyses as summaries
   * @throws IllegalArgumentException when the filter's {@code feedback} is not a known filter
   */
  public List<AnalysisSummary> search(AnalysisFilter filter, int limit) {
    Predicate<AnalysisRecord> matches = matcher(filter);
    return snapshot().reversed().stream()
        .filter(matches)
        .limit(Math.clamp(limit, 1, MAX_LIMIT))
        .map(AnalysisSummary::of)
        .toList();
  }

  /**
   * Records a review of a saved analysis, replacing any earlier one.
   *
   * @param id the analysis id
   * @param verdict whether the analysis found the real root cause
   * @param note optional note; secrets in it are masked as in the rest of the saved analysis
   * @return the updated analysis, or empty when the id is unknown
   * @throws IllegalArgumentException when {@code verdict} is missing
   */
  public Optional<AnalysisRecord> recordFeedback(String id, FeedbackVerdict verdict, String note) {
    if (verdict == null) throw new IllegalArgumentException("verdict is required");
    String cleanNote = note == null || note.isBlank() ? null : mask(note.strip());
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
   * Records the GitHub issue an analysis's postmortem was opened as.
   *
   * @param id the analysis id
   * @param issue the issue
   * @return the updated analysis, or empty when the id is unknown
   */
  public Optional<AnalysisRecord> recordPostmortemIssue(String id, PostmortemIssue issue) {
    if (id == null) return Optional.empty();
    synchronized (records) {
      AnalysisRecord current = records.get(id);
      if (current == null) return Optional.empty();
      AnalysisRecord updated = current.withPostmortemIssue(issue);
      records.put(id, updated);
      write(updated);
      log.info("Analysis {} postmortem opened as {}#{}", id, issue.repo(), issue.number());
      return Optional.of(updated);
    }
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

  /**
   * Adds up incidents over the last few days: counts per day, severity and source, the files that
   * keep coming up, and incidents that keep coming back.
   *
   * @param days days to cover, up to and including today, clamped to 1..90
   * @param zone time zone the days are counted in
   * @return the trends
   */
  public IncidentTrends trends(int days, ZoneId zone) {
    return TrendCalculator.compute(
        snapshot(), clock.instant(), days, zone, AnalysisHistoryService::textOf);
  }

  /**
   * Lists saved analyses in full for an export, newest first, with the same filters as {@link
   * #search(String, String, String, int)}.
   *
   * @param query optional text to find in the issue description or root cause (case-insensitive)
   * @param severity optional severity to match (case-insensitive)
   * @param feedback optional review filter, as in {@code search}
   * @param days optional: only analyses saved in the last this many days (1 to 3650)
   * @param limit most analyses, clamped to 1..{@value #MAX_EXPORT}
   * @return matching analyses, newest first
   * @throws IllegalArgumentException when {@code feedback} is not a known filter, or {@code days}
   *     is out of range
   */
  public List<AnalysisRecord> export(
      String query, String severity, String feedback, Integer days, int limit) {
    return export(AnalysisFilter.of(query, severity, feedback), days, limit);
  }

  /**
   * Lists saved analyses that match a filter in full, newest first, for export.
   *
   * @param filter which analyses to export; text, severity, review, source, repository and commit
   * @param days optional: only analyses saved in the last this many days (1 to 3650)
   * @param limit most analyses, clamped to 1..{@value #MAX_EXPORT}
   * @return matching analyses, newest first
   * @throws IllegalArgumentException when the filter's {@code feedback} is not a known filter, or
   *     {@code days} is out of range
   */
  public List<AnalysisRecord> export(AnalysisFilter filter, Integer days, int limit) {
    if (days != null && (days < 1 || days > MAX_EXPORT_DAYS)) {
      throw new IllegalArgumentException("days must be between 1 and " + MAX_EXPORT_DAYS);
    }
    Instant since = days == null ? null : clock.instant().minus(Duration.ofDays(days));
    Predicate<AnalysisRecord> matches = matcher(filter);
    return snapshot().reversed().stream()
        .filter(r -> since == null || (r.createdAt() != null && !r.createdAt().isBefore(since)))
        .filter(matches)
        .limit(Math.clamp(limit, 1, MAX_EXPORT))
        .toList();
  }

  /**
   * Finds saved analyses that read like the given one: similar issue, root cause, evidence, files
   * and review notes.
   *
   * @param id the analysis to compare against
   * @param limit most results, clamped to 1..{@value #MAX_SIMILAR}
   * @return the most similar analyses first, or empty when the id is unknown
   */
  public Optional<List<SimilarAnalysis>> similarTo(String id, int limit) {
    if (id == null) return Optional.empty();
    List<AnalysisRecord> snapshot = snapshot();
    Optional<AnalysisRecord> target = snapshot.stream().filter(r -> id.equals(r.id())).findFirst();
    if (target.isEmpty()) return Optional.empty();
    int size = Math.clamp(limit, 1, MAX_SIMILAR);
    List<Match> matches =
        rank(textOf(target.get()), snapshot, r -> !id.equals(r.id()), size, MIN_SIMILARITY);
    return Optional.of(
        matches.stream().map(m -> SimilarAnalysis.of(m.record(), m.score())).toList());
  }

  /**
   * Describes reviewed past analyses that look like a new issue, for the analysis prompt. Only
   * analyses someone has reviewed are used, so the model sees what the team confirmed or corrected.
   *
   * @param issueText the new issue's description and log summary
   * @return a prompt section, or an empty string when nothing similar has been reviewed or the
   *     feature is off
   */
  public String pastIncidentsForPrompt(String issueText) {
    if (!enabled || !pastIncidentsInPrompt || issueText == null || issueText.isBlank()) return "";
    List<AnalysisRecord> snapshot = snapshot();
    List<Match> matches =
        rank(
            issueText,
            snapshot,
            r -> r.feedback() != null && r.result() != null,
            PROMPT_MAX_INCIDENTS,
            PROMPT_MIN_SIMILARITY);
    if (matches.isEmpty()) return "";
    StringBuilder sb = new StringBuilder(PAST_INCIDENTS_HEADER);
    int n = 1;
    for (Match m : matches) {
      AnalysisRecord r = m.record();
      AnalysisFeedback f = r.feedback();
      sb.append('\n')
          .append(n++)
          .append(". Issue (")
          .append(LocalDate.ofInstant(r.createdAt(), ZoneOffset.UTC))
          .append("): ")
          .append(clip(r.issueDescription()))
          .append("\n   Root cause given: ")
          .append(clip(r.result().rootCause()))
          .append("\n   Review: ")
          .append(describe(f.verdict()));
      if (f.note() != null) sb.append(". Reviewer's note: ").append(clip(f.note()));
      sb.append('\n');
    }
    return sb.toString();
  }

  private static String describe(FeedbackVerdict verdict) {
    return switch (verdict) {
      case CORRECT -> "confirmed correct";
      case PARTIAL -> "partly correct";
      case WRONG -> "marked wrong";
    };
  }

  private static String clip(String text) {
    if (text == null) return "";
    String flat = text.replaceAll("\\s+", " ").strip();
    return flat.length() <= PROMPT_TEXT_LENGTH
        ? flat
        : flat.substring(0, PROMPT_TEXT_LENGTH - 1) + "…";
  }

  private record Match(AnalysisRecord record, double score) {}

  /**
   * Scores candidates against a query text. Word weights come from every analysis in {@code pool},
   * so words common to most incidents count for little.
   */
  private static List<Match> rank(
      String query,
      List<AnalysisRecord> pool,
      Predicate<AnalysisRecord> candidate,
      int limit,
      double minScore) {
    Map<String, Integer> queryTerms = TextSimilarity.terms(query);
    if (queryTerms.isEmpty()) return List.of();
    List<Map<String, Integer>> docs = new ArrayList<>();
    for (AnalysisRecord r : pool) docs.add(TextSimilarity.terms(textOf(r)));
    List<Map<String, Integer>> withQuery = new ArrayList<>(docs);
    withQuery.add(queryTerms);
    Map<String, Double> idf = TextSimilarity.idf(withQuery);
    List<Match> matches = new ArrayList<>();
    for (int i = 0; i < pool.size(); i++) {
      AnalysisRecord r = pool.get(i);
      if (!candidate.test(r)) continue;
      double score = TextSimilarity.cosine(queryTerms, docs.get(i), idf);
      if (score >= minScore) matches.add(new Match(r, score));
    }
    return matches.stream()
        .sorted(
            Comparator.comparingDouble(Match::score)
                .reversed()
                .thenComparing(m -> m.record().createdAt(), Comparator.reverseOrder()))
        .limit(limit)
        .toList();
  }

  private static String textOf(AnalysisRecord r) {
    StringBuilder sb = new StringBuilder();
    appendLine(sb, r.issueDescription());
    if (r.result() != null) {
      appendLine(sb, r.result().rootCause());
      if (r.result().evidenceFromLogs() != null) {
        r.result().evidenceFromLogs().forEach(e -> appendLine(sb, e));
      }
      if (r.result().codeSnippets() != null) {
        r.result().codeSnippets().forEach(c -> appendLine(sb, fileName(c.filePath())));
      }
    }
    if (r.feedback() != null) appendLine(sb, r.feedback().note());
    return sb.toString();
  }

  /** Only the file's own name counts, so shared folders like {@code src/main/java} don't. */
  private static String fileName(String path) {
    if (path == null) return null;
    int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
    return path.substring(slash + 1);
  }

  private static void appendLine(StringBuilder sb, String text) {
    if (text != null) sb.append(text).append('\n');
  }

  private List<AnalysisRecord> snapshot() {
    synchronized (records) {
      return new ArrayList<>(records.values());
    }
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

  /** Combines every part of a filter; blank parts match everything. */
  private static Predicate<AnalysisRecord> matcher(AnalysisFilter filter) {
    if (filter == null) return r -> true;
    Predicate<AnalysisRecord> matches = feedbackFilter(filter.feedback());
    String query = filter.query();
    if (query != null && !query.isBlank()) {
      String needle = query.toLowerCase(Locale.ROOT);
      matches = matches.and(r -> matchesText(r, needle));
    }
    String severity = filter.severity();
    if (severity != null && !severity.isBlank()) {
      matches = matches.and(r -> matchesSeverity(r, severity));
    }
    String source = filter.source();
    if (source != null && !source.isBlank()) {
      matches = matches.and(r -> source.strip().equalsIgnoreCase(r.source()));
    }
    String repo = filter.repo();
    if (repo != null && !trimRepo(repo).isEmpty()) {
      String wanted = trimRepo(repo);
      matches = matches.and(r -> r.repoPath() != null && trimRepo(r.repoPath()).contains(wanted));
    }
    String commit = filter.commit();
    if (commit != null && !commit.isBlank()) {
      String hash = commit.strip().toLowerCase(Locale.ROOT);
      matches = matches.and(r -> namesCommit(r, hash));
    }
    return matches;
  }

  /** Lower-cases a repository path or URL and drops a trailing {@code /} or {@code .git}. */
  private static String trimRepo(String repo) {
    String value = repo.strip().toLowerCase(Locale.ROOT);
    while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
    if (value.endsWith(".git")) value = value.substring(0, value.length() - 4);
    return value;
  }

  /**
   * Whether an analysis named this commit as a suspect or related commit. Saved ids are short, so a
   * full hash matches the short id it starts with, and a short hash matches longer ids.
   */
  private static boolean namesCommit(AnalysisRecord r, String hash) {
    if (r.result() == null) return false;
    List<String> ids = new ArrayList<>();
    r.result().suspectCommits().forEach(c -> ids.add(c.commitId()));
    if (r.result().relatedCommits() != null) {
      r.result().relatedCommits().forEach(c -> ids.add(c.commitId()));
    }
    for (String id : ids) {
      if (id == null || id.length() < 4) continue;
      String saved = id.toLowerCase(Locale.ROOT);
      if (saved.startsWith(hash) || hash.startsWith(saved)) return true;
    }
    return false;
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

  /** Drops analyses older than the maximum age. Callers hold the {@code records} lock. */
  private int dropExpired() {
    if (maxAge == null) return 0;
    Instant cutoff = clock.instant().minus(maxAge);
    int removed = 0;
    Iterator<AnalysisRecord> it = records.values().iterator();
    while (it.hasNext()) {
      AnalysisRecord r = it.next();
      if (r.createdAt().isBefore(cutoff)) {
        it.remove();
        delete(r.id());
        removed++;
      }
    }
    return removed;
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
      int expired = dropExpired();
      if (expired > 0) log.info("Deleted {} saved analyses older than {}", expired, maxAge);
    }
    log.info("Loaded {} saved analyses from {}", records.size(), dir);
  }
}
