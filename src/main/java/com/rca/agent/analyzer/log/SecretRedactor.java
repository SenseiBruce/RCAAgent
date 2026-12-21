package com.rca.agent.analyzer.log;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Masks secrets that often end up in logs (API keys, tokens, passwords, private keys, credentials
 * in URLs) so they aren't sent to the LLM provider. Each secret is replaced by {@code
 * [REDACTED:<kind>]}, which still tells the model that a value was there.
 *
 * <p>It is meant for log lines and issue descriptions, not source code: the {@code key=value} rule
 * would also mask ordinary assignments in code.
 */
public final class SecretRedactor {

  /** What {@link #redact(String)} returns: the masked text and how many secrets were masked. */
  public record Result(String text, int count) {}

  private record Rule(String kind, Pattern pattern, int keepGroup) {}

  /** Rules that mask a whole match; run in this order, most specific first. */
  private static final List<Rule> RULES =
      List.of(
          new Rule(
              "private-key",
              Pattern.compile(
                  "-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z ]*PRIVATE KEY-----"),
              0),
          new Rule(
              "url-credentials",
              Pattern.compile("(?i)\\b([a-z][a-z0-9+.-]*://)[^\\s/@\"'<>]+(?=@[^\\s/@])"),
              1),
          new Rule(
              "jwt",
              Pattern.compile("\\beyJ[A-Za-z0-9_-]{5,}\\.eyJ[A-Za-z0-9_-]{5,}\\.[A-Za-z0-9_-]+"),
              0),
          new Rule(
              "auth-header",
              Pattern.compile(
                  "(?i)\\b((?:Bearer|Basic)\\s+)(?=[A-Za-z0-9._~+/=-]*[0-9])"
                      + "[A-Za-z0-9._~+/=-]{8,}"),
              1),
          new Rule("aws-key", Pattern.compile("\\b(?:AKIA|ASIA)[0-9A-Z]{16}\\b"), 0),
          new Rule(
              "github-token",
              Pattern.compile("\\b(?:ghp|gho|ghs|ghu|ghr)_[A-Za-z0-9]{20,}|\\bgithub_pat_\\w{20,}"),
              0),
          new Rule("slack-token", Pattern.compile("\\bxox[abposr]-[A-Za-z0-9-]{10,}"), 0),
          new Rule(
              "api-key",
              Pattern.compile(
                  "\\bsk-(?:proj-|ant-)?[A-Za-z0-9_-]{20,}|\\b[sr]k_(?:live|test)_[A-Za-z0-9]{10,}"
                      + "|\\bAIza[0-9A-Za-z_-]{35}\\b"),
              0));

  /**
   * {@code password=...}, {@code "api_key": "..."}, {@code X-Api-Key: ...} and the like. The key
   * must end with the secret word or continue after a {@code _} or {@code -}, so {@code
   * max_tokens=4096} and {@code PasswordPolicy.java:31} are left alone.
   */
  private static final Pattern KEY_VALUE =
      Pattern.compile(
          "(?i)(?<![A-Za-z0-9_-])([A-Za-z0-9_-]*?"
              + "(?:password|passwd|pwd|secret|token|api[_-]?key|access[_-]?key|private[_-]?key"
              + "|credentials?)"
              + "(?:[_-][A-Za-z0-9_-]*)?)"
              + "([\"']?\\s*[:=]\\s*[\"']?)"
              + "([^\\s\"',;&}\\]]+)");

  /** Values after a secret-looking key that are left as they are, because they hide nothing. */
  private static final Set<String> HARMLESS_VALUES =
      Set.of("null", "none", "true", "false", "undefined", "empty", "nil", "redacted");

  private static final Pattern LOWERCASE_WORD = Pattern.compile("[a-z]+");

  private SecretRedactor() {}

  /**
   * Masks the secrets in a text.
   *
   * @param text the text, may be {@code null}
   * @return the masked text ({@code null} stays {@code null}) and how many secrets were masked
   */
  public static Result redact(String text) {
    if (text == null || text.isEmpty()) return new Result(text, 0);
    String masked = text;
    int count = 0;
    for (Rule rule : RULES) {
      Matcher m = rule.pattern().matcher(masked);
      StringBuilder sb = new StringBuilder();
      while (m.find()) {
        String kept = rule.keepGroup() == 0 ? "" : m.group(rule.keepGroup());
        m.appendReplacement(sb, Matcher.quoteReplacement(kept + marker(rule.kind())));
        count++;
      }
      m.appendTail(sb);
      masked = sb.toString();
    }
    Matcher m = KEY_VALUE.matcher(masked);
    StringBuilder sb = new StringBuilder();
    while (m.find()) {
      String value = m.group(3);
      if (isHarmless(value)) {
        m.appendReplacement(sb, Matcher.quoteReplacement(m.group()));
        continue;
      }
      m.appendReplacement(sb, Matcher.quoteReplacement(m.group(1) + m.group(2) + marker("secret")));
      count++;
    }
    m.appendTail(sb);
    return new Result(sb.toString(), count);
  }

  private static boolean isHarmless(String value) {
    if (value.startsWith("[REDACTED") || value.startsWith("${") || value.startsWith("<")) {
      return true;
    }
    if (value.chars().allMatch(c -> c == '*')) return true;
    return HARMLESS_VALUES.contains(value.toLowerCase(Locale.ROOT))
        || LOWERCASE_WORD.matcher(value).matches();
  }

  private static String marker(String kind) {
    return "[REDACTED:" + kind + "]";
  }
}
