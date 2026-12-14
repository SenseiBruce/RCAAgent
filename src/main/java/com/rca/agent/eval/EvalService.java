package com.rca.agent.eval;

import com.rca.agent.config.RcaProperties;
import com.rca.agent.config.RcaProperties.EvalProperties;
import com.rca.agent.llm.LlmProvider;
import com.rca.agent.model.RcaResponse;
import com.rca.agent.service.RcaService;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Runs the evaluation set of past incidents through the agent and scores each answer.
 *
 * <p>Off by default, because every case is a real LLM call. Only one run happens at a time, so
 * repeated requests cannot multiply provider calls. Runs are not saved to the analysis history.
 */
@Service
public class EvalService {

  private static final Logger log = LoggerFactory.getLogger(EvalService.class);

  private final RcaService rcaService;
  private final LlmProvider llmProvider;
  private final EvalProperties properties;
  private final List<EvalCase> cases;
  private final Clock clock;
  private final EvalHistory history;
  private final AtomicBoolean running = new AtomicBoolean(false);

  @Autowired
  public EvalService(RcaService rcaService, LlmProvider llmProvider, RcaProperties properties) {
    this(
        rcaService,
        llmProvider,
        properties.getEval(),
        new EvalCaseLoader().load(properties.getEval().getDir()),
        Clock.systemUTC(),
        new EvalHistory(properties.getEval().getResultsDir()));
  }

  EvalService(
      RcaService rcaService,
      LlmProvider llmProvider,
      EvalProperties properties,
      List<EvalCase> cases,
      Clock clock) {
    this(rcaService, llmProvider, properties, cases, clock, new EvalHistory(null));
  }

  EvalService(
      RcaService rcaService,
      LlmProvider llmProvider,
      EvalProperties properties,
      List<EvalCase> cases,
      Clock clock,
      EvalHistory history) {
    this.history = history;
    this.rcaService = rcaService;
    this.llmProvider = llmProvider;
    this.properties = properties;
    this.cases = List.copyOf(cases);
    this.clock = clock;
    log.info("Loaded {} evaluation cases", this.cases.size());
  }

  /** Returns whether evaluation runs are turned on. */
  public boolean isEnabled() {
    return properties.isEnabled();
  }

  /** Returns every case in the evaluation set. */
  public List<EvalCase> cases() {
    return cases;
  }

  /**
   * Runs cases one after another and scores them.
   *
   * @param caseIds ids to run; {@code null} or empty runs every case
   * @return the scored report
   * @throws EvalDisabledException when evaluation runs are turned off
   * @throws UnknownEvalCaseException when an id is not in the set
   * @throws EvalRunningException when another run has not finished yet
   */
  public EvalReport run(List<String> caseIds) {
    if (!properties.isEnabled()) {
      throw new EvalDisabledException();
    }
    List<EvalCase> selected = select(caseIds);
    if (!running.compareAndSet(false, true)) {
      throw new EvalRunningException();
    }
    try {
      return runCases(selected);
    } finally {
      running.set(false);
    }
  }

  private EvalReport runCases(List<EvalCase> selected) {
    Instant startedAt = clock.instant();
    List<EvalCaseResult> results = new ArrayList<>();
    for (EvalCase evalCase : selected) {
      results.add(runOne(evalCase));
    }
    int passed = (int) results.stream().filter(EvalCaseResult::passed).count();
    double average = results.stream().mapToDouble(EvalCaseResult::score).average().orElse(0.0);
    average = Math.round(average * 1000.0) / 1000.0;
    log.info(
        "Evaluation run with {}: {} of {} passed, average score {}",
        llmProvider.name(),
        passed,
        results.size(),
        average);
    EvalReport report =
        new EvalReport(
            llmProvider.name(),
            startedAt,
            properties.getPassThreshold(),
            results.size(),
            passed,
            average,
            List.copyOf(results));
    report = report.withRun(UUID.randomUUID().toString(), history.compareWithPrevious(report));
    history.save(report);
    return report;
  }

  /**
   * Lists earlier runs, newest first.
   *
   * @return the saved reports
   * @throws EvalDisabledException when evaluation runs are turned off
   */
  public List<EvalReport> runs() {
    if (!properties.isEnabled()) {
      throw new EvalDisabledException();
    }
    return history.list();
  }

  /**
   * Finds an earlier run.
   *
   * @param id the run's id
   * @return the report
   * @throws EvalDisabledException when evaluation runs are turned off
   * @throws EvalRunNotFoundException when no saved run has that id
   */
  public EvalReport runById(String id) {
    if (!properties.isEnabled()) {
      throw new EvalDisabledException();
    }
    return history.find(id).orElseThrow(EvalRunNotFoundException::new);
  }

  private List<EvalCase> select(List<String> caseIds) {
    if (caseIds == null || caseIds.isEmpty()) {
      return cases;
    }
    Set<String> wanted = new LinkedHashSet<>(caseIds);
    List<EvalCase> selected = cases.stream().filter(c -> wanted.contains(c.id())).toList();
    if (selected.size() != wanted.size()) {
      Set<String> unknown = new LinkedHashSet<>(wanted);
      selected.forEach(c -> unknown.remove(c.id()));
      throw new UnknownEvalCaseException(unknown);
    }
    return selected;
  }

  private EvalCaseResult runOne(EvalCase evalCase) {
    long start = System.nanoTime();
    try {
      RcaResponse response = rcaService.analyzeWithoutSaving(evalCase.toRequest());
      return EvalScorer.score(evalCase, response, properties.getPassThreshold(), elapsedMs(start));
    } catch (RuntimeException e) {
      log.warn("Evaluation case {} failed: {}", evalCase.id(), e.getMessage());
      return EvalScorer.failed(evalCase, e.getClass().getSimpleName(), elapsedMs(start));
    }
  }

  private static long elapsedMs(long start) {
    return (System.nanoTime() - start) / 1_000_000;
  }
}
