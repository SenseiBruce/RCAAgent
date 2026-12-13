package com.rca.agent.history;

import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Read-only API over saved analyses.
 *
 * <ul>
 *   <li>{@code GET /api/v1/rca/analyses} — newest first, with optional {@code q}, {@code severity}
 *       and {@code limit}
 *   <li>{@code GET /api/v1/rca/analyses/{id}} — one saved analysis in full
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/rca/analyses")
public class HistoryController {

  private final AnalysisHistoryService history;

  public HistoryController(AnalysisHistoryService history) {
    this.history = history;
  }

  /**
   * Lists saved analyses, newest first.
   *
   * @param q optional text to find in the issue description or root cause
   * @param severity optional severity filter, such as {@code HIGH}
   * @param limit page size (1 to 100, default 20)
   * @return matching analyses as summaries
   */
  @GetMapping
  public ResponseEntity<List<AnalysisSummary>> list(
      @RequestParam(required = false) String q,
      @RequestParam(required = false) String severity,
      @RequestParam(defaultValue = "20") int limit) {
    return ResponseEntity.ok(history.search(q, severity, limit));
  }

  /**
   * Returns one saved analysis.
   *
   * @param id the analysis id
   * @return the saved analysis
   */
  @GetMapping("/{id}")
  public ResponseEntity<AnalysisRecord> get(@PathVariable String id) {
    return ResponseEntity.ok(history.find(id).orElseThrow(() -> new AnalysisNotFoundException(id)));
  }
}
