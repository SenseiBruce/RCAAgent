package com.rca.agent.history;

import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * API over saved analyses.
 *
 * <ul>
 *   <li>{@code GET /api/v1/rca/analyses} — newest first, with optional {@code q}, {@code severity},
 *       {@code feedback} and {@code limit}
 *   <li>{@code GET /api/v1/rca/analyses/stats} — how many analyses were reviewed, and how many of
 *       those were right
 *   <li>{@code GET /api/v1/rca/analyses/{id}} — one saved analysis in full
 *   <li>{@code GET /api/v1/rca/analyses/{id}/similar} — saved analyses that read like it
 *   <li>{@code PUT /api/v1/rca/analyses/{id}/feedback} — review an analysis
 *   <li>{@code DELETE /api/v1/rca/analyses/{id}/feedback} — remove its review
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
   * @param feedback optional review filter: {@code correct}, {@code partial}, {@code wrong}, {@code
   *     reviewed} or {@code none}
   * @param limit page size (1 to 100, default 20)
   * @return matching analyses as summaries
   */
  @GetMapping
  public ResponseEntity<List<AnalysisSummary>> list(
      @RequestParam(required = false) String q,
      @RequestParam(required = false) String severity,
      @RequestParam(required = false) String feedback,
      @RequestParam(defaultValue = "20") int limit) {
    return ResponseEntity.ok(history.search(q, severity, feedback, limit));
  }

  /**
   * Counts reviews of saved analyses.
   *
   * @return review counts and accuracy
   */
  @GetMapping("/stats")
  public ResponseEntity<FeedbackStats> stats() {
    return ResponseEntity.ok(history.feedbackStats());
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

  /**
   * Lists saved analyses that read like the given one, most similar first.
   *
   * @param id the analysis id
   * @param limit most results (1 to 20, default 5)
   * @return similar analyses with their scores
   */
  @GetMapping("/{id}/similar")
  public ResponseEntity<List<SimilarAnalysis>> similar(
      @PathVariable String id, @RequestParam(defaultValue = "5") int limit) {
    return ResponseEntity.ok(
        history.similarTo(id, limit).orElseThrow(() -> new AnalysisNotFoundException(id)));
  }

  /**
   * Reviews a saved analysis, replacing any earlier review.
   *
   * @param id the analysis id
   * @param request the verdict and an optional note
   * @return the saved analysis with its review
   */
  @PutMapping("/{id}/feedback")
  public ResponseEntity<AnalysisRecord> putFeedback(
      @PathVariable String id, @Valid @RequestBody FeedbackRequest request) {
    return ResponseEntity.ok(
        history
            .recordFeedback(id, request.verdict(), request.note())
            .orElseThrow(() -> new AnalysisNotFoundException(id)));
  }

  /**
   * Removes the review of a saved analysis.
   *
   * @param id the analysis id
   * @return the saved analysis without a review
   */
  @DeleteMapping("/{id}/feedback")
  public ResponseEntity<AnalysisRecord> deleteFeedback(@PathVariable String id) {
    return ResponseEntity.ok(
        history.clearFeedback(id).orElseThrow(() -> new AnalysisNotFoundException(id)));
  }
}
