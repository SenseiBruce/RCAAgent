package com.rca.agent.eval;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps the latest evaluation reports, so a run can be compared with the one before it. When a
 * directory is set, each report is also written there as {@code <id>.json} and read back at start.
 */
public class EvalHistory {

  static final int MAX_RUNS = 50;
  static final double DROP = 0.1;
  static final int MAX_DROPS = 5;

  private static final Logger log = LoggerFactory.getLogger(EvalHistory.class);
  private static final Pattern ID =
      Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
  private static final String SUFFIX = ".json";

  private final Path dir;
  private final List<EvalReport> runs = new ArrayList<>();
  private final ObjectMapper mapper =
      new ObjectMapper()
          .registerModule(new JavaTimeModule())
          .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
          .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

  /**
   * Creates the history.
   *
   * @param dir directory for saved reports, or {@code null} or blank to keep them in memory only
   */
  public EvalHistory(String dir) {
    this.dir = dir == null || dir.isBlank() ? null : Path.of(dir);
    load();
  }

  /**
   * Compares a report with the latest saved run of the same provider.
   *
   * @param report the new report
   * @return the comparison, or {@code null} when there is no earlier run or no case in common
   */
  public synchronized EvalComparison compareWithPrevious(EvalReport report) {
    EvalReport previous =
        runs.stream()
            .filter(r -> r.provider() != null && r.provider().equals(report.provider()))
            .reduce((a, b) -> b)
            .orElse(null);
    return previous == null ? null : compare(previous, report);
  }

  static EvalComparison compare(EvalReport previous, EvalReport current) {
    Map<String, EvalCaseResult> before = new HashMap<>();
    for (EvalCaseResult r : previous.results()) before.put(r.id(), r);

    int compared = 0;
    int passedBefore = 0;
    int passedNow = 0;
    double sumBefore = 0;
    double sumNow = 0;
    List<String> newlyFailing = new ArrayList<>();
    List<String> newlyPassing = new ArrayList<>();
    List<EvalComparison.ScoreChange> drops = new ArrayList<>();
    for (EvalCaseResult now : current.results()) {
      EvalCaseResult was = before.get(now.id());
      if (was == null) continue;
      compared++;
      if (was.passed()) passedBefore++;
      if (now.passed()) passedNow++;
      sumBefore += was.score();
      sumNow += now.score();
      if (was.passed() && !now.passed()) newlyFailing.add(now.id());
      if (!was.passed() && now.passed()) newlyPassing.add(now.id());
      if (was.score() - now.score() >= DROP - 1e-9) {
        drops.add(new EvalComparison.ScoreChange(now.id(), was.score(), now.score()));
      }
    }
    if (compared == 0) return null;
    drops.sort(
        Comparator.comparingDouble((EvalComparison.ScoreChange c) -> c.after() - c.before())
            .thenComparing(EvalComparison.ScoreChange::id));
    return new EvalComparison(
        previous.id(),
        previous.startedAt(),
        compared,
        passedBefore,
        passedNow,
        round(sumBefore / compared),
        round(sumNow / compared),
        List.copyOf(newlyFailing),
        List.copyOf(newlyPassing),
        List.copyOf(drops.subList(0, Math.min(MAX_DROPS, drops.size()))));
  }

  /**
   * Saves a report that has an id. Only the latest {@value #MAX_RUNS} are kept in memory.
   *
   * @param report the report
   */
  public synchronized void save(EvalReport report) {
    runs.add(report);
    trim();
    write(report);
  }

  /**
   * Returns the saved runs, newest first.
   *
   * @return the reports
   */
  public synchronized List<EvalReport> list() {
    List<EvalReport> newestFirst = new ArrayList<>(runs);
    java.util.Collections.reverse(newestFirst);
    return newestFirst;
  }

  /**
   * Finds a saved run, in memory or, for one older than the latest {@value #MAX_RUNS}, in the
   * directory.
   *
   * @param id the run's id
   * @return the report, or empty when there is none with that id
   */
  public synchronized Optional<EvalReport> find(String id) {
    if (id == null || !ID.matcher(id).matches()) return Optional.empty();
    Optional<EvalReport> inMemory = runs.stream().filter(r -> id.equals(r.id())).findFirst();
    if (inMemory.isPresent() || dir == null) return inMemory;
    Path file = dir.resolve(id + SUFFIX);
    return Files.isRegularFile(file) ? read(file) : Optional.empty();
  }

  private Optional<EvalReport> read(Path file) {
    try {
      EvalReport report = mapper.readValue(file.toFile(), EvalReport.class);
      if (stripSuffix(file).equals(report.id()) && report.results() != null) {
        return Optional.of(report);
      }
    } catch (IOException e) {
      log.warn("Skipping unreadable evaluation run {}: {}", file, e.getMessage());
    }
    return Optional.empty();
  }

  private void trim() {
    runs.sort(
        Comparator.comparing(
            EvalReport::startedAt, Comparator.nullsFirst(Comparator.naturalOrder())));
    while (runs.size() > MAX_RUNS) runs.remove(0);
  }

  private void write(EvalReport report) {
    if (dir == null || report.id() == null || !ID.matcher(report.id()).matches()) return;
    Path target = dir.resolve(report.id() + SUFFIX);
    Path tmp = dir.resolve(report.id() + SUFFIX + ".tmp");
    try {
      Files.createDirectories(dir);
      mapper.writeValue(tmp.toFile(), report);
      try {
        Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException e) {
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
      }
    } catch (IOException e) {
      log.warn("Could not save evaluation run {}: {}", report.id(), e.getMessage());
      try {
        Files.deleteIfExists(tmp);
      } catch (IOException ignored) {
        // nothing more to do
      }
    }
  }

  private void load() {
    if (dir == null || !Files.isDirectory(dir)) return;
    try (Stream<Path> files = Files.list(dir)) {
      files
          .filter(p -> p.getFileName().toString().endsWith(SUFFIX))
          .filter(p -> ID.matcher(stripSuffix(p)).matches())
          .forEach(
              p ->
                  read(p)
                      .ifPresent(
                          report -> {
                            // Trim as we go, so memory stays bounded however many are on disk.
                            runs.add(report);
                            if (runs.size() > MAX_RUNS) trim();
                          }));
    } catch (IOException e) {
      log.warn("Could not read evaluation runs from {}: {}", dir, e.getMessage());
    }
    trim();
    log.info("Loaded {} saved evaluation runs", runs.size());
  }

  private static String stripSuffix(Path p) {
    String name = p.getFileName().toString();
    return name.substring(0, name.length() - SUFFIX.length());
  }

  private static double round(double value) {
    return Math.round(value * 1000.0) / 1000.0;
  }
}
