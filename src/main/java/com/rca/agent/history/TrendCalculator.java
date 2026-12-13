package com.rca.agent.history;

import com.rca.agent.history.IncidentTrends.DayCount;
import com.rca.agent.history.IncidentTrends.HotFile;
import com.rca.agent.history.IncidentTrends.RecurringIncident;
import com.rca.agent.model.RcaResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

/** Works out {@link IncidentTrends} from saved analyses. */
final class TrendCalculator {

  static final int MAX_DAYS = 90;
  static final int MAX_HOT_FILES = 10;
  static final int MAX_RECURRING = 5;
  static final int MAX_IDS = 10;

  /** How alike two incidents must read to count as the same problem coming back. */
  static final double RECURRING_SIMILARITY = 0.35;

  private static final List<String> SEVERITY_ORDER = List.of("CRITICAL", "HIGH", "MEDIUM", "LOW");
  private static final String UNKNOWN = "UNKNOWN";

  private TrendCalculator() {}

  /**
   * Works out trends for the days up to and including today.
   *
   * @param records saved analyses, in any order
   * @param now the current time
   * @param days days to cover, clamped to 1..{@value #MAX_DAYS}
   * @param zone time zone the days are counted in
   * @param text the text that describes an analysis, for finding ones that read alike
   * @return the trends
   */
  static IncidentTrends compute(
      List<AnalysisRecord> records,
      Instant now,
      int days,
      ZoneId zone,
      Function<AnalysisRecord, String> text) {
    int span = Math.clamp(days, 1, MAX_DAYS);
    LocalDate today = now.atZone(zone).toLocalDate();
    LocalDate firstDay = today.minusDays(span - 1L);
    Instant from = firstDay.atStartOfDay(zone).toInstant();
    Instant to = today.plusDays(1).atStartOfDay(zone).toInstant();

    List<AnalysisRecord> inWindow =
        records.stream()
            .filter(r -> r.createdAt() != null)
            .filter(r -> !r.createdAt().isBefore(from) && r.createdAt().isBefore(to))
            .sorted(Comparator.comparing(AnalysisRecord::createdAt).reversed())
            .toList();

    Map<String, Integer> bySeverity = new HashMap<>();
    Map<String, Integer> bySource = new HashMap<>();
    for (AnalysisRecord r : inWindow) {
      bySeverity.merge(severityOf(r), 1, Integer::sum);
      bySource.merge(
          r.source() == null ? UNKNOWN.toLowerCase(Locale.ROOT) : r.source(), 1, Integer::sum);
    }
    List<String> severities = orderSeverities(bySeverity.keySet());

    return new IncidentTrends(
        from,
        to,
        zone.getId(),
        span,
        inWindow.size(),
        ordered(bySeverity, severities),
        byCountDescending(bySource),
        perDay(inWindow, firstDay, span, zone, severities),
        hotFiles(inWindow),
        recurring(inWindow, text));
  }

  private static List<DayCount> perDay(
      List<AnalysisRecord> inWindow,
      LocalDate firstDay,
      int span,
      ZoneId zone,
      List<String> severities) {
    Map<LocalDate, Map<String, Integer>> counts = new TreeMap<>();
    for (int i = 0; i < span; i++) counts.put(firstDay.plusDays(i), new HashMap<>());
    for (AnalysisRecord r : inWindow) {
      Map<String, Integer> day = counts.get(r.createdAt().atZone(zone).toLocalDate());
      if (day != null) day.merge(severityOf(r), 1, Integer::sum);
    }
    List<DayCount> result = new ArrayList<>();
    counts.forEach(
        (date, bySeverity) ->
            result.add(
                new DayCount(
                    date.toString(),
                    bySeverity.values().stream().mapToInt(Integer::intValue).sum(),
                    ordered(bySeverity, severities))));
    return result;
  }

  private static List<HotFile> hotFiles(List<AnalysisRecord> newestFirst) {
    Map<String, List<AnalysisRecord>> byFile = new LinkedHashMap<>();
    for (AnalysisRecord r : newestFirst) {
      for (String file : filesOf(r.result())) {
        byFile.computeIfAbsent(file, k -> new ArrayList<>()).add(r);
      }
    }
    return byFile.entrySet().stream()
        .filter(e -> e.getValue().size() >= 2)
        .map(
            e ->
                new HotFile(
                    e.getKey(),
                    e.getValue().size(),
                    e.getValue().get(0).createdAt(),
                    ids(e.getValue())))
        .sorted(
            Comparator.comparingInt(HotFile::incidents)
                .reversed()
                .thenComparing(HotFile::lastSeen, Comparator.reverseOrder())
                .thenComparing(HotFile::path))
        .limit(MAX_HOT_FILES)
        .toList();
  }

  /** Each file an analysis names once, from its code snippets and related commits. */
  static Set<String> filesOf(RcaResponse result) {
    Set<String> files = new LinkedHashSet<>();
    if (result == null) return files;
    if (result.codeSnippets() != null) {
      for (RcaResponse.CodeSnippet c : result.codeSnippets()) {
        addFile(files, c == null ? null : c.filePath());
      }
    }
    if (result.relatedCommits() != null) {
      for (RcaResponse.GitChange g : result.relatedCommits()) {
        if (g == null || g.filesChanged() == null) continue;
        g.filesChanged().forEach(f -> addFile(files, f));
      }
    }
    return files;
  }

  private static void addFile(Set<String> files, String path) {
    if (path == null) return;
    String clean = path.trim().replace('\\', '/');
    while (clean.startsWith("./")) clean = clean.substring(2);
    if (!clean.isEmpty()) files.add(clean);
  }

  /**
   * Groups incidents that read alike. Starting from the newest, each incident not yet grouped
   * gathers the older ungrouped ones that read like it.
   */
  private static List<RecurringIncident> recurring(
      List<AnalysisRecord> newestFirst, Function<AnalysisRecord, String> text) {
    int n = newestFirst.size();
    List<Map<String, Integer>> docs = new ArrayList<>(n);
    for (AnalysisRecord r : newestFirst) docs.add(TextSimilarity.terms(text.apply(r)));
    Map<String, Double> idf = TextSimilarity.idf(docs);
    boolean[] grouped = new boolean[n];
    List<RecurringIncident> groups = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      if (grouped[i] || docs.get(i).isEmpty()) continue;
      List<AnalysisRecord> members = new ArrayList<>();
      members.add(newestFirst.get(i));
      for (int j = i + 1; j < n; j++) {
        if (grouped[j]) continue;
        if (TextSimilarity.cosine(docs.get(i), docs.get(j), idf) >= RECURRING_SIMILARITY) {
          grouped[j] = true;
          members.add(newestFirst.get(j));
        }
      }
      if (members.size() < 2) continue;
      grouped[i] = true;
      AnalysisSummary newest = AnalysisSummary.of(members.get(0));
      groups.add(
          new RecurringIncident(
              newest.issueDescription(),
              newest.severity(),
              members.size(),
              members.get(members.size() - 1).createdAt(),
              members.get(0).createdAt(),
              ids(members)));
    }
    return groups.stream()
        .sorted(
            Comparator.comparingInt(RecurringIncident::count)
                .reversed()
                .thenComparing(RecurringIncident::lastSeen, Comparator.reverseOrder()))
        .limit(MAX_RECURRING)
        .toList();
  }

  private static List<String> ids(List<AnalysisRecord> newestFirst) {
    return newestFirst.stream().map(AnalysisRecord::id).limit(MAX_IDS).toList();
  }

  private static String severityOf(AnalysisRecord r) {
    String severity = r.result() == null ? null : r.result().severity();
    return severity == null || severity.isBlank()
        ? UNKNOWN
        : severity.trim().toUpperCase(Locale.ROOT);
  }

  /** Known severities from most to least severe, then any others alphabetically, then unknown. */
  private static List<String> orderSeverities(Set<String> seen) {
    List<String> order = new ArrayList<>();
    for (String s : SEVERITY_ORDER) if (seen.contains(s)) order.add(s);
    seen.stream()
        .filter(s -> !SEVERITY_ORDER.contains(s) && !UNKNOWN.equals(s))
        .sorted()
        .forEach(order::add);
    if (seen.contains(UNKNOWN)) order.add(UNKNOWN);
    return order;
  }

  private static Map<String, Integer> ordered(Map<String, Integer> counts, List<String> keys) {
    Map<String, Integer> result = new LinkedHashMap<>();
    for (String key : keys) result.put(key, counts.getOrDefault(key, 0));
    return result;
  }

  private static Map<String, Integer> byCountDescending(Map<String, Integer> counts) {
    Map<String, Integer> result = new LinkedHashMap<>();
    counts.entrySet().stream()
        .sorted(
            Map.Entry.<String, Integer>comparingByValue()
                .reversed()
                .thenComparing(Map.Entry.comparingByKey()))
        .forEach(e -> result.put(e.getKey(), e.getValue()));
    return result;
  }
}
