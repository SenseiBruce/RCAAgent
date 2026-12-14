package com.rca.agent.history;

import com.rca.agent.model.RcaResponse;
import com.rca.agent.model.RcaResponse.CodeSnippet;
import com.rca.agent.model.RcaResponse.GitChange;
import com.rca.agent.model.RcaResponse.SuspectCommit;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a saved analysis into a Markdown postmortem draft: what happened, the root cause, evidence,
 * related changes, code, action items, the team's review and similar past incidents.
 */
public final class PostmortemRenderer {

  private static final DateTimeFormatter TIME =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);
  private static final DateTimeFormatter DAY =
      DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);
  private static final Pattern BACKTICKS = Pattern.compile("`+");
  private static final Pattern INLINE_MARKUP = Pattern.compile("[\\\\`*_\\[\\]<>~]");
  private static final Pattern BLOCK_MARKER = Pattern.compile("^(\\d+)([.)])|^([#>+=|-])");
  private static final int TITLE_LENGTH = 120;

  private PostmortemRenderer() {}

  /**
   * Renders the postmortem.
   *
   * @param record the saved analysis
   * @param similar similar past analyses to list at the end; may be empty
   * @return the postmortem as Markdown
   */
  public static String render(AnalysisRecord record, List<SimilarAnalysis> similar) {
    RcaResponse result = record.result();
    StringBuilder md = new StringBuilder();
    md.append("# Postmortem: ").append(title(record.issueDescription())).append("\n\n");

    md.append("| | |\n|---|---|\n");
    row(md, "Severity", result == null ? null : result.severity());
    row(md, "Analyzed", format(TIME, record.createdAt()));
    row(md, "Started by", record.source());
    row(md, "Repository", repository(record));
    row(md, "Review", review(record.feedback()));
    row(md, "Analysis id", record.id());

    section(md, "What happened");
    paragraph(md, record.issueDescription());

    section(md, "Root cause");
    paragraph(md, result == null ? null : result.rootCause());

    if (result != null && notEmpty(result.evidenceFromLogs())) {
      section(md, "Evidence from logs");
      codeBlock(md, "text", String.join("\n", result.evidenceFromLogs()));
    }

    if (result != null && notEmpty(result.suspectCommits())) {
      section(md, "Suspect changes");
      for (SuspectCommit c : result.suspectCommits()) {
        md.append("- ")
            .append(code(c.commitId()))
            .append(' ')
            .append(inline(c.message()))
            .append(" (")
            .append(inline(c.author()))
            .append(')');
        if (notEmpty(c.reasons())) {
          List<String> reasons = c.reasons().stream().map(PostmortemRenderer::inline).toList();
          md.append(": ").append(String.join("; ", reasons));
        }
        md.append('\n');
      }
    }

    if (result != null && notEmpty(result.relatedCommits())) {
      section(md, "Related changes");
      for (GitChange c : result.relatedCommits()) {
        md.append("- ")
            .append(code(c.commitId()))
            .append(' ')
            .append(inline(c.message()))
            .append(" (")
            .append(inline(c.author()))
            .append(", ")
            .append(format(TIME, c.timestamp()))
            .append(')');
        if (notEmpty(c.filesChanged())) {
          List<String> files = c.filesChanged().stream().map(PostmortemRenderer::code).toList();
          md.append(": ").append(String.join(", ", files));
        }
        md.append('\n');
      }
    }

    if (result != null && notEmpty(result.codeSnippets())) {
      section(md, "Code at the error locations");
      for (CodeSnippet s : result.codeSnippets()) {
        md.append("### ")
            .append(code(s.filePath()))
            .append(" line ")
            .append(s.lineNumber())
            .append("\n\n");
        codeBlock(md, "", s.snippet());
      }
    }

    section(md, "Action items");
    if (result != null && notEmpty(result.recommendations())) {
      result.recommendations().forEach(r -> md.append("- [ ] ").append(inline(r)).append('\n'));
    } else {
      md.append("- [ ] Add the follow-up work here\n");
    }

    AnalysisFeedback feedback = record.feedback();
    if (feedback != null) {
      section(md, "Review");
      md.append(review(feedback)).append(".\n");
      if (feedback.note() != null) {
        md.append('\n');
        paragraph(md, feedback.note());
      }
    }

    if (similar != null && !similar.isEmpty()) {
      section(md, "Similar past incidents");
      for (SimilarAnalysis s : similar) {
        md.append("- ")
            .append(format(DAY, s.createdAt()))
            .append(": ")
            .append(inline(s.issueDescription()))
            .append(" (")
            .append(s.severity() == null ? "no severity" : inline(s.severity()))
            .append(s.feedback() == null ? "" : ", " + label(s.feedback()).toLowerCase(Locale.ROOT))
            .append(", analysis ")
            .append(code(s.id()))
            .append(")\n");
      }
    }

    md.append("\n---\n\n_Draft written by RCA Agent from analysis ")
        .append(code(record.id()))
        .append(". Check it before sharing._\n");
    return md.toString();
  }

  /**
   * A safe file name for the postmortem, from the first characters of the analysis id.
   *
   * @param record the saved analysis
   * @return a name like {@code rca-1f2e3d4c.md}
   */
  public static String fileName(AnalysisRecord record) {
    String id = record.id() == null ? "" : record.id().replaceAll("[^A-Za-z0-9-]", "");
    return "rca-" + (id.isEmpty() ? "analysis" : id.substring(0, Math.min(8, id.length()))) + ".md";
  }

  private static void section(StringBuilder md, String heading) {
    md.append("\n## ").append(heading).append("\n\n");
  }

  private static void paragraph(StringBuilder md, String text) {
    if (text == null || text.isBlank()) {
      md.append("_Not recorded._\n");
      return;
    }
    for (String line : text.strip().split("\\R")) {
      md.append(blockSafe(line.strip())).append('\n');
    }
  }

  /**
   * Escapes a line of saved text so it reads as plain text: no headings, quotes, lists, tables,
   * links, emphasis or HTML of its own.
   */
  static String blockSafe(String line) {
    String escaped = escapeInline(line);
    Matcher m = BLOCK_MARKER.matcher(escaped);
    if (!m.find()) return escaped;
    if (m.group(1) != null) return m.group(1) + "\\" + escaped.substring(m.group(1).length());
    return "\\" + escaped;
  }

  /** One line of saved text, escaped so it reads as plain text inside a line of Markdown. */
  static String inline(String text) {
    return escapeInline(oneLine(text));
  }

  private static String escapeInline(String text) {
    return INLINE_MARKUP.matcher(text).replaceAll(m -> Matcher.quoteReplacement("\\" + m.group()));
  }

  private static void row(StringBuilder md, String name, String value) {
    if (value == null || value.isBlank()) return;
    md.append("| ").append(name).append(" | ").append(cell(value)).append(" |\n");
  }

  private static String cell(String value) {
    return inline(value).replace("|", "\\|");
  }

  private static String repository(AnalysisRecord record) {
    if (record.repoPath() == null || record.repoPath().isBlank()) return null;
    boolean noBranch = record.branch() == null || record.branch().isBlank();
    return noBranch ? record.repoPath() : record.repoPath() + " @ " + record.branch();
  }

  private static String review(AnalysisFeedback feedback) {
    if (feedback == null || feedback.verdict() == null) return null;
    String when = format(DAY, feedback.reviewedAt());
    return label(feedback.verdict()) + (when == null ? "" : " (reviewed " + when + ")");
  }

  private static String label(FeedbackVerdict verdict) {
    return switch (verdict) {
      case CORRECT -> "Correct";
      case PARTIAL -> "Partly correct";
      case WRONG -> "Wrong";
    };
  }

  private static String format(DateTimeFormatter formatter, Instant instant) {
    return instant == null ? null : formatter.format(instant);
  }

  private static boolean notEmpty(List<?> list) {
    return list != null && !list.isEmpty();
  }

  private static String title(String text) {
    String line = oneLine(text);
    if (line.isEmpty()) return "Untitled incident";
    return escapeInline(
        line.length() <= TITLE_LENGTH ? line : line.substring(0, TITLE_LENGTH - 1) + "…");
  }

  private static String oneLine(String text) {
    return text == null ? "" : text.replaceAll("\\s+", " ").strip();
  }

  /** Inline code that stays intact even when the text holds backticks. */
  static String code(String text) {
    String value = oneLine(text);
    String ticks = "`".repeat(longestRun(value) + 1);
    String pad = value.startsWith("`") || value.endsWith("`") ? " " : "";
    return ticks + pad + value + pad + ticks;
  }

  /** A fenced block whose fence is longer than any backtick run inside it. */
  private static void codeBlock(StringBuilder md, String language, String text) {
    String body = text == null ? "" : text.stripTrailing();
    String fence = "`".repeat(Math.max(3, longestRun(body) + 1));
    md.append(fence).append(language).append('\n').append(body).append('\n');
    md.append(fence).append("\n\n");
  }

  private static int longestRun(String text) {
    int longest = 0;
    Matcher m = BACKTICKS.matcher(text);
    while (m.find()) longest = Math.max(longest, m.group().length());
    return longest;
  }
}
