package com.rca.agent.analyzer.git;

import com.rca.agent.model.RcaResponse.GitChange;
import com.rca.agent.model.RcaResponse.SuspectCommit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Picks the recent commits most likely to have caused a failure: those that last changed the lines
 * the errors point at, then those that changed the files the errors point at.
 */
public final class SuspectCommitRanker {

  /** How many lines either side of an error line count as "near" it. */
  static final int RADIUS = 3;

  static final int MAX_SUSPECTS = 3;
  private static final int LINE_SCORE = 3;
  private static final int FILE_SCORE = 1;
  private static final Pattern BLAME_LINE = Pattern.compile("^([0-9a-f]{7,40}) \\(.*\\) L(\\d+): ");

  private SuspectCommitRanker() {}

  /**
   * Where an error points, with the commits that last changed the lines around it.
   *
   * @param path the file as the error names it, or its path in the repository when found
   * @param line the error line, or 0 when unknown
   * @param blamedCommits short ids of the commits that last changed the lines near {@code line}
   */
  public record ErrorLocation(String path, int line, Set<String> blamedCommits) {}

  /**
   * Ranks the commits.
   *
   * @param commits recent commits, newest first
   * @param locations where the errors point
   * @return up to {@value #MAX_SUSPECTS} suspects, most likely first; newer first on a tie
   */
  public static List<SuspectCommit> rank(List<GitChange> commits, List<ErrorLocation> locations) {
    if (commits == null || commits.isEmpty() || locations == null || locations.isEmpty()) {
      return List.of();
    }
    record Scored(int score, int order, SuspectCommit commit) {}
    List<Scored> scored = new ArrayList<>();
    for (int i = 0; i < commits.size(); i++) {
      GitChange c = commits.get(i);
      Set<String> reasons = new LinkedHashSet<>();
      int score = 0;
      Set<String> filesMatched = new LinkedHashSet<>();
      for (ErrorLocation loc : locations) {
        if (loc.line() > 0 && blamed(loc, c.commitId())) {
          score += LINE_SCORE;
          reasons.add("last changed the lines around " + name(loc.path()) + ":" + loc.line());
        }
        String changed = changedFile(c.filesChanged(), loc.path());
        if (changed != null && filesMatched.add(changed)) {
          score += FILE_SCORE;
          reasons.add("changed " + changed + ", which the errors point at");
        }
      }
      if (score > 0) {
        scored.add(
            new Scored(
                score,
                i,
                new SuspectCommit(
                    c.commitId(), c.author(), c.message(), c.timestamp(), List.copyOf(reasons))));
      }
    }
    scored.sort(Comparator.comparingInt((Scored s) -> -s.score()).thenComparingInt(Scored::order));
    return scored.stream().limit(MAX_SUSPECTS).map(Scored::commit).toList();
  }

  /**
   * Reads the commits that last changed the lines near a line from blame output in the form {@code
   * <id> (<author>) L<n>: <code>}.
   *
   * @param blame blame output for a whole file
   * @param line the error line
   * @return short ids of those commits
   */
  public static Set<String> commitsNear(String blame, int line) {
    Set<String> ids = new LinkedHashSet<>();
    if (blame == null || line <= 0) return ids;
    for (String row : blame.split("\n")) {
      Matcher m = BLAME_LINE.matcher(row);
      if (!m.find()) continue;
      int n;
      try {
        n = Integer.parseInt(m.group(2));
      } catch (NumberFormatException e) {
        continue;
      }
      if (Math.abs(n - line) <= RADIUS) ids.add(m.group(1).toLowerCase(Locale.ROOT));
    }
    return ids;
  }

  /**
   * Formats the suspects for the model's prompt.
   *
   * @param suspects the ranked suspects
   * @return a prompt section, or an empty string when there are none
   */
  public static String summarizeForLlm(List<SuspectCommit> suspects) {
    if (suspects == null || suspects.isEmpty()) return "";
    StringBuilder sb =
        new StringBuilder(
            "\nLIKELY SUSPECT COMMITS (in the time window, touching what the errors point at;"
                + " check them against the evidence):\n");
    for (SuspectCommit s : suspects) {
      sb.append(
          String.format(
              "[%s] %s - %s: %s%n",
              s.commitId(), s.author(), s.message(), String.join("; ", s.reasons())));
    }
    return sb.toString();
  }

  private static boolean blamed(ErrorLocation loc, String commitId) {
    if (commitId == null || loc.blamedCommits() == null) return false;
    String id = commitId.toLowerCase(Locale.ROOT);
    for (String b : loc.blamedCommits()) {
      if (b.startsWith(id) || id.startsWith(b)) return true;
    }
    return false;
  }

  /** The changed file the error path names: the same path, or one ending in it. */
  private static String changedFile(List<String> files, String errorPath) {
    if (files == null || errorPath == null || errorPath.isBlank()) return null;
    String wanted = errorPath.replace('\\', '/');
    while (wanted.startsWith("./")) wanted = wanted.substring(2);
    for (String f : files) {
      if (f == null) continue;
      if (f.equals(wanted) || f.endsWith("/" + wanted)) return f;
    }
    return null;
  }

  private static String name(String path) {
    int slash = path.lastIndexOf('/');
    return slash >= 0 ? path.substring(slash + 1) : path;
  }
}
