package com.rca.agent.history;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Scores how alike two pieces of incident text are, with TF-IDF weighted cosine similarity.
 *
 * <p>Words are lowercased, and identifiers are also split at camel case and underscores, so {@code
 * HikariPool} matches {@code hikari pool}. Very short words, numbers and common words are ignored.
 */
final class TextSimilarity {

  private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}_]+");
  private static final Pattern CAMEL = Pattern.compile("(?<=[a-z0-9])(?=[A-Z])|_");
  private static final int MIN_LENGTH = 3;
  private static final String STOP_WORD_LIST =
      "the and for with that this from was were are has have had not but after before when while"
          + " into onto than then there their which would could should about because only also all"
          + " any some our its out can may will been being did does error errors warn warning info"
          + " debug trace log logs issue failed fails failing failure";
  private static final Set<String> STOP_WORDS = Set.of(STOP_WORD_LIST.split(" "));

  private TextSimilarity() {}

  /**
   * Counts the meaningful words in a text.
   *
   * @param text any text; {@code null} counts as empty
   * @return word counts
   */
  static Map<String, Integer> terms(String text) {
    Map<String, Integer> counts = new HashMap<>();
    if (text == null || text.isBlank()) return counts;
    Matcher m = WORD.matcher(text);
    while (m.find()) {
      String word = m.group();
      add(counts, word);
      String[] parts = CAMEL.split(word);
      if (parts.length > 1) {
        for (String part : parts) add(counts, part);
      }
    }
    return counts;
  }

  private static void add(Map<String, Integer> counts, String raw) {
    String word = raw.toLowerCase(Locale.ROOT);
    if (word.length() < MIN_LENGTH || STOP_WORDS.contains(word) || isNumber(word)) return;
    counts.merge(word, 1, Integer::sum);
  }

  private static boolean isNumber(String word) {
    for (int i = 0; i < word.length(); i++) {
      if (!Character.isDigit(word.charAt(i))) return false;
    }
    return true;
  }

  /**
   * Inverse document frequency of each word across a set of documents, smoothed so that words found
   * everywhere still count a little.
   *
   * @param documents word counts of each document
   * @return weight of each word
   */
  static Map<String, Double> idf(List<Map<String, Integer>> documents) {
    Map<String, Integer> df = new HashMap<>();
    for (Map<String, Integer> doc : documents) {
      for (String word : doc.keySet()) df.merge(word, 1, Integer::sum);
    }
    int n = documents.size();
    Map<String, Double> idf = new HashMap<>();
    df.forEach((word, count) -> idf.put(word, Math.log((n + 1.0) / (count + 1.0)) + 1.0));
    return idf;
  }

  /**
   * Cosine similarity of two documents with TF-IDF weights.
   *
   * @param a word counts of the first document
   * @param b word counts of the second document
   * @param idf word weights from {@link #idf(List)}
   * @return similarity from 0 (nothing shared) to 1 (same words in the same proportions)
   */
  static double cosine(Map<String, Integer> a, Map<String, Integer> b, Map<String, Double> idf) {
    if (a.isEmpty() || b.isEmpty()) return 0;
    double dot = 0;
    for (Map.Entry<String, Integer> e : a.entrySet()) {
      Integer other = b.get(e.getKey());
      if (other != null) {
        double w = idf.getOrDefault(e.getKey(), 1.0);
        dot += e.getValue() * w * other * w;
      }
    }
    if (dot == 0) return 0;
    return dot / (norm(a, idf) * norm(b, idf));
  }

  private static double norm(Map<String, Integer> doc, Map<String, Double> idf) {
    double sum = 0;
    for (Map.Entry<String, Integer> e : doc.entrySet()) {
      double v = e.getValue() * idf.getOrDefault(e.getKey(), 1.0);
      sum += v * v;
    }
    return Math.sqrt(sum);
  }
}
