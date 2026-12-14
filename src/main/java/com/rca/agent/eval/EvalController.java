package com.rca.agent.eval;

import java.time.Instant;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Evaluation API, available when {@code rca.eval.enabled} is true.
 *
 * <ul>
 *   <li>{@code GET /api/v1/rca/eval/cases} — the cases in the set
 *   <li>{@code POST /api/v1/rca/eval/runs} — run all cases, or those named in {@code caseIds}, and
 *       return the scored report, compared with the previous run
 *   <li>{@code GET /api/v1/rca/eval/runs} — earlier runs, newest first
 *   <li>{@code GET /api/v1/rca/eval/runs/{id}} — one earlier run's report
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/rca/eval")
public class EvalController {

  private final EvalService evalService;

  public EvalController(EvalService evalService) {
    this.evalService = evalService;
  }

  /** One case as listed by {@code GET /cases}, without its logs. */
  public record CaseSummary(String id, String title, List<String> expectedSeverities) {}

  /**
   * One earlier run as listed by {@code GET /runs}.
   *
   * @param id the run's id
   * @param provider the LLM provider that answered
   * @param startedAt when the run started
   * @param total number of cases run
   * @param passed number of cases that passed
   * @param averageScore mean score over all cases
   * @param newlyFailing ids of cases that passed in the run before it and failed in this one
   */
  public record RunSummary(
      String id,
      String provider,
      Instant startedAt,
      int total,
      int passed,
      double averageScore,
      List<String> newlyFailing) {

    static RunSummary of(EvalReport report) {
      return new RunSummary(
          report.id(),
          report.provider(),
          report.startedAt(),
          report.total(),
          report.passed(),
          report.averageScore(),
          report.comparison() == null ? List.of() : report.comparison().newlyFailing());
    }
  }

  /** Body of {@code POST /runs}. */
  public record RunRequest(List<String> caseIds) {}

  /**
   * Lists the evaluation cases.
   *
   * @return id, title and expected severities of each case
   */
  @GetMapping("/cases")
  public ResponseEntity<List<CaseSummary>> cases() {
    if (!evalService.isEnabled()) {
      throw new EvalDisabledException();
    }
    return ResponseEntity.ok(
        evalService.cases().stream()
            .map(c -> new CaseSummary(c.id(), c.title(), c.expected().severities()))
            .toList());
  }

  /**
   * Runs the evaluation set and scores each answer.
   *
   * @param request optional body naming the cases to run
   * @return the scored report
   */
  @PostMapping("/runs")
  public ResponseEntity<EvalReport> run(@RequestBody(required = false) RunRequest request) {
    return ResponseEntity.ok(evalService.run(request == null ? null : request.caseIds()));
  }

  /**
   * Lists earlier runs, newest first.
   *
   * @param limit most runs to return, 1 to 50
   * @return a summary of each run
   */
  @GetMapping("/runs")
  public ResponseEntity<List<RunSummary>> runs(@RequestParam(defaultValue = "20") int limit) {
    int capped = Math.max(1, Math.min(limit, EvalHistory.MAX_RUNS));
    return ResponseEntity.ok(
        evalService.runs().stream().limit(capped).map(RunSummary::of).toList());
  }

  /**
   * Returns one earlier run's report.
   *
   * @param id the run's id
   * @return the report, with its comparison
   */
  @GetMapping("/runs/{id}")
  public ResponseEntity<EvalReport> runById(@PathVariable String id) {
    return ResponseEntity.ok(evalService.runById(id));
  }
}
