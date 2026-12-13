package com.rca.agent.eval;

import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Evaluation API, available when {@code rca.eval.enabled} is true.
 *
 * <ul>
 *   <li>{@code GET /api/v1/rca/eval/cases} — the cases in the set
 *   <li>{@code POST /api/v1/rca/eval/runs} — run all cases, or those named in {@code caseIds}, and
 *       return the scored report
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
}
