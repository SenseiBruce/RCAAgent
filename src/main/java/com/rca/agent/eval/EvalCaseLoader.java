package com.rca.agent.eval;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * Reads evaluation cases: the bundled set under {@code classpath:eval/incidents/}, then any extra
 * {@code *.json} files in a directory. A file that can't be read, or a case whose id is already
 * taken, is skipped with a warning.
 */
public class EvalCaseLoader {

  static final String BUNDLED_PATTERN = "classpath*:eval/incidents/*.json";
  private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9-]{0,63}");
  private static final Logger log = LoggerFactory.getLogger(EvalCaseLoader.class);

  private final ObjectMapper mapper =
      new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

  /**
   * Loads the bundled cases and those in {@code extraDir}.
   *
   * @param extraDir directory with more case files, or {@code null} or blank for none
   * @return valid cases, bundled ones first, each group sorted by file name
   */
  public List<EvalCase> load(String extraDir) {
    List<EvalCase> cases = new ArrayList<>();
    Set<String> ids = new HashSet<>();
    try {
      Resource[] resources =
          new PathMatchingResourcePatternResolver().getResources(BUNDLED_PATTERN);
      List<Resource> sorted = new ArrayList<>(List.of(resources));
      sorted.sort(Comparator.comparing(r -> String.valueOf(r.getFilename())));
      for (Resource resource : sorted) {
        try (InputStream in = resource.getInputStream()) {
          add(cases, ids, read(in), resource.getFilename());
        } catch (IOException | RuntimeException e) {
          log.warn("Skipping evaluation case {}: {}", resource.getFilename(), e.getMessage());
        }
      }
    } catch (IOException e) {
      log.warn("Could not list bundled evaluation cases: {}", e.getMessage());
    }
    if (extraDir != null && !extraDir.isBlank()) {
      loadDir(Path.of(extraDir), cases, ids);
    }
    return List.copyOf(cases);
  }

  private void loadDir(Path dir, List<EvalCase> cases, Set<String> ids) {
    if (!Files.isDirectory(dir)) {
      log.warn("Evaluation case directory {} does not exist", dir);
      return;
    }
    try (Stream<Path> files = Files.list(dir)) {
      for (Path file :
          files.filter(p -> p.getFileName().toString().endsWith(".json")).sorted().toList()) {
        try (InputStream in = Files.newInputStream(file)) {
          add(cases, ids, read(in), file.getFileName().toString());
        } catch (IOException | RuntimeException e) {
          log.warn("Skipping evaluation case {}: {}", file, e.getMessage());
        }
      }
    } catch (IOException e) {
      log.warn("Could not list evaluation cases in {}: {}", dir, e.getMessage());
    }
  }

  EvalCase read(InputStream in) throws IOException {
    EvalCase evalCase = mapper.readValue(in, EvalCase.class);
    validate(evalCase);
    return evalCase;
  }

  static void validate(EvalCase evalCase) {
    if (evalCase.id() == null || !ID.matcher(evalCase.id()).matches()) {
      throw new IllegalArgumentException("id must be lower-case letters, digits and dashes");
    }
    if (evalCase.issueDescription() == null || evalCase.issueDescription().isBlank()) {
      throw new IllegalArgumentException("issueDescription is required");
    }
    if (evalCase.expected() == null) {
      throw new IllegalArgumentException("expected is required");
    }
    if (evalCase.expected().rootCauseKeywords().isEmpty()
        && evalCase.expected().severities().isEmpty()) {
      throw new IllegalArgumentException("expected needs rootCauseKeywords or severities");
    }
  }

  private static void add(List<EvalCase> cases, Set<String> ids, EvalCase evalCase, String file) {
    if (!ids.add(evalCase.id())) {
      log.warn("Skipping evaluation case {}: id {} is already used", file, evalCase.id());
      return;
    }
    cases.add(evalCase);
  }
}
