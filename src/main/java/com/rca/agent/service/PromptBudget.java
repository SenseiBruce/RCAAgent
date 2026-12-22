package com.rca.agent.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Keeps a rendered prompt under a character budget by shortening its longest sections.
 *
 * <p>The template's own text and the sections in {@code keep} (such as the issue description) are
 * never cut. What is left of the budget is shared out evenly between the other sections that the
 * template uses: a section shorter than its share keeps all of it and hands the rest on, so only
 * the longest sections are cut, each to the same size. A cut section keeps its start and its end,
 * broken at line ends, with a note in the middle saying how much was left out.
 */
public final class PromptBudget {

  /** The smallest a cut section is made, so it still says something. */
  static final int MIN_SECTION_CHARS = 200;

  /** Share of a cut section's room given to its start; the rest goes to its end. */
  private static final double HEAD_SHARE = 2.0 / 3.0;

  private PromptBudget() {}

  /**
   * What fitting a prompt into its budget did.
   *
   * @param variables the values to render, with long sections cut
   * @param cutSections how many characters were left out of each cut section, in template order
   */
  public record Result(Map<String, String> variables, Map<String, Integer> cutSections) {

    /**
     * Whether any section was cut.
     *
     * @return {@code true} when something was left out
     */
    public boolean wasCut() {
      return !cutSections.isEmpty();
    }
  }

  /**
   * Shortens the longest sections so the rendered prompt fits in {@code maxChars}.
   *
   * @param template the prompt template with {@code {{name}}} placeholders
   * @param variables the values for each placeholder
   * @param maxChars the budget in characters; {@code 0} or less means no limit
   * @param keep sections that are never cut
   * @return the values to render, and what was cut
   */
  public static Result fit(
      String template, Map<String, String> variables, int maxChars, Set<String> keep) {
    if (maxChars <= 0) return new Result(variables, Map.of());

    int fixed = template.length();
    List<String> cuttable = new ArrayList<>();
    Map<String, Integer> uses = new LinkedHashMap<>();
    int total = fixed;
    for (Map.Entry<String, String> e : variables.entrySet()) {
      String placeholder = "{{" + e.getKey() + "}}";
      int count = occurrences(template, placeholder);
      if (count == 0) continue;
      int length = e.getValue() == null ? 0 : e.getValue().length();
      fixed -= count * placeholder.length();
      total += count * (length - placeholder.length());
      uses.put(e.getKey(), count);
      if (keep.contains(e.getKey())) {
        fixed += count * length;
      } else if (length > 0) {
        cuttable.add(e.getKey());
      }
    }
    if (total <= maxChars || cuttable.isEmpty()) return new Result(variables, Map.of());

    Map<String, Integer> limits = shares(variables, cuttable, uses, maxChars - fixed);
    Map<String, String> fitted = new LinkedHashMap<>(variables);
    Map<String, Integer> dropped = new LinkedHashMap<>();
    for (String name : cuttable) {
      String value = variables.get(name);
      int limit = limits.get(name);
      if (value.length() <= limit) continue;
      Cut shortened = cut(value, limit);
      fitted.put(name, shortened.text());
      dropped.put(name, shortened.dropped());
    }
    return new Result(fitted, dropped);
  }

  /**
   * Shares {@code room} out between the sections: each section gets an even share of what is left,
   * and a section that needs less than that hands the difference on to the others.
   */
  private static Map<String, Integer> shares(
      Map<String, String> variables, List<String> sections, Map<String, Integer> uses, int room) {
    List<String> pending = new ArrayList<>(sections);
    pending.sort((a, b) -> Integer.compare(need(variables, uses, a), need(variables, uses, b)));
    Map<String, Integer> limits = new LinkedHashMap<>();
    int left = Math.max(0, room);
    int remainingUses = pending.stream().mapToInt(uses::get).sum();
    for (String name : pending) {
      int count = uses.get(name);
      int share = remainingUses == 0 ? 0 : left / remainingUses;
      int length = variables.get(name).length();
      int limit = Math.max(MIN_SECTION_CHARS, Math.min(length, share));
      limits.put(name, limit);
      left = Math.max(0, left - limit * count);
      remainingUses -= count;
    }
    return limits;
  }

  private static int need(Map<String, String> variables, Map<String, Integer> uses, String name) {
    return variables.get(name).length() * uses.get(name);
  }

  /**
   * Cuts {@code value} to about {@code limit} characters, keeping its start and end and breaking at
   * line ends where it can.
   *
   * @param value the section
   * @param limit the most characters to keep, note included
   * @return the shortened section
   */
  static String shorten(String value, int limit) {
    return cut(value, limit).text();
  }

  /** A shortened section and how many of its characters were left out. */
  private record Cut(String text, int dropped) {}

  private static Cut cut(String value, int limit) {
    if (value.length() <= limit) return new Cut(value, 0);
    int room = Math.max(0, limit - note(value.length()).length());
    int headEnd = lineBreakAtOrBefore(value, (int) (room * HEAD_SHARE));
    int tailStart = lineBreakAtOrAfter(value, Math.max(headEnd, value.length() - (room - headEnd)));
    int dropped = tailStart - headEnd;
    if (dropped <= 0) return new Cut(value, 0);
    return new Cut(
        value.substring(0, headEnd) + note(dropped) + value.substring(tailStart), dropped);
  }

  private static String note(int dropped) {
    return "\n[... " + dropped + " characters left out to fit the prompt size limit ...]\n";
  }

  /**
   * The end of the last whole line within the first {@code max} characters, or {@code max} when
   * that would give up more than half of them.
   */
  private static int lineBreakAtOrBefore(String value, int max) {
    int end = Math.min(Math.max(max, 0), value.length());
    if (end == 0) return 0;
    int newline = value.lastIndexOf('\n', end - 1);
    return newline >= 0 && newline + 1 > end / 2 ? newline + 1 : end;
  }

  /**
   * The start of the first whole line at or after {@code min}, or {@code min} when that would give
   * up more than half of what follows it.
   */
  private static int lineBreakAtOrAfter(String value, int min) {
    int start = Math.min(Math.max(min, 0), value.length());
    if (start == 0 || start == value.length() || value.charAt(start - 1) == '\n') return start;
    int newline = value.indexOf('\n', start);
    int tailLength = value.length() - start;
    return newline >= 0 && newline + 1 - start <= tailLength / 2 ? newline + 1 : start;
  }

  private static int occurrences(String template, String placeholder) {
    int count = 0;
    for (int i = template.indexOf(placeholder);
        i >= 0;
        i = template.indexOf(placeholder, i + placeholder.length())) {
      count++;
    }
    return count;
  }
}
