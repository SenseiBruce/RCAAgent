package com.rca.agent.service;

import com.rca.agent.config.RcaProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

/**
 * Loads and renders prompt templates from external files.
 *
 * <p>Prompts are loaded from:
 *
 * <ol>
 *   <li>Custom file path specified via environment variable (highest priority)
 *   <li>Classpath resource under {@code prompts/} (default)
 * </ol>
 *
 * Supports {@code {{variable}}} template placeholders.
 *
 * <p>A rendered prompt is kept under {@code rca.llm.prompt-max-chars} ({@code
 * RCA_PROMPT_MAX_CHARS}) by shortening its longest sections, so a huge log paste or a long git
 * history doesn't make the provider reject the request; the issue description is never cut.
 */
@Service
public class PromptService {

  private static final Logger log = LoggerFactory.getLogger(PromptService.class);

  /** Sections of the RCA prompt that are never shortened to fit the size limit. */
  private static final Set<String> NEVER_CUT = Set.of("issueDescription");

  private final String rcaPromptTemplate;
  private final int maxChars;

  /** Creates a prompt service with no size limit. */
  public PromptService() {
    this(0);
  }

  /**
   * Creates a prompt service that keeps prompts under the configured size limit.
   *
   * @param properties the service settings
   */
  @Autowired
  public PromptService(RcaProperties properties) {
    this(properties.getLlm().getPromptMaxChars());
  }

  PromptService(int maxChars) {
    this.rcaPromptTemplate = loadPrompt("rca-analysis.txt", "RCA_PROMPT_PATH");
    this.maxChars = maxChars;
    log.info("Loaded RCA analysis prompt ({} chars)", rcaPromptTemplate.length());
  }

  /**
   * Renders the RCA analysis prompt with the given variables, shortening the longest sections when
   * the prompt would be over the size limit.
   *
   * @param variables map of placeholder names to values (without {{ }})
   * @return the fully rendered prompt string
   */
  public String renderRcaPrompt(Map<String, String> variables) {
    PromptBudget.Result fitted =
        PromptBudget.fit(rcaPromptTemplate, variables, maxChars, NEVER_CUT);
    if (fitted.wasCut()) {
      log.warn(
          "RCA prompt was over the {} character limit (RCA_PROMPT_MAX_CHARS); left out {}",
          maxChars,
          fitted.cutSections());
    }
    return render(rcaPromptTemplate, fitted.variables());
  }

  /**
   * Loads a prompt template, checking env override first, then classpath.
   *
   * @param classpathFile filename under {@code prompts/} on the classpath
   * @param envVariable environment variable name for custom file path override
   * @return the prompt template content
   */
  String loadPrompt(String classpathFile, String envVariable) {
    // Check env variable for custom file path
    String customPath = System.getenv(envVariable);
    if (customPath != null && !customPath.isBlank()) {
      try {
        String content = Files.readString(Path.of(customPath), StandardCharsets.UTF_8);
        log.info("Loaded prompt from custom path: {} (via {})", customPath, envVariable);
        return content;
      } catch (IOException e) {
        log.warn(
            "Failed to load prompt from {}: {}, falling back to classpath",
            customPath,
            e.getMessage());
      }
    }

    // Fall back to classpath
    try {
      var resource = new ClassPathResource("prompts/" + classpathFile);
      String content = resource.getContentAsString(StandardCharsets.UTF_8);
      log.info("Loaded prompt from classpath: prompts/{}", classpathFile);
      return content;
    } catch (IOException e) {
      log.error("Failed to load prompt from classpath: prompts/{}", classpathFile, e);
      throw new IllegalStateException("Cannot load prompt: " + classpathFile, e);
    }
  }

  private String render(String template, Map<String, String> variables) {
    String result = template;
    for (Map.Entry<String, String> entry : variables.entrySet()) {
      result = result.replace("{{" + entry.getKey() + "}}", entry.getValue());
    }
    return result;
  }
}
