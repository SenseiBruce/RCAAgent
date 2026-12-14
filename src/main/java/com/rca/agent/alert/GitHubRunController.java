package com.rca.agent.alert;

import com.rca.agent.model.RcaResponse;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Analyzes a failed GitHub Actions run from its link. */
@RestController
@RequestMapping("/api/v1/rca/analyze")
public class GitHubRunController {

  private final GitHubRunAnalyzer analyzer;

  /**
   * Creates the controller.
   *
   * @param analyzer analyzes runs
   */
  public GitHubRunController(GitHubRunAnalyzer analyzer) {
    this.analyzer = analyzer;
  }

  /**
   * Analyzes the run the link points at.
   *
   * @param request the run's link
   * @return the analysis, saved to history
   */
  @PostMapping("/github-run")
  public ResponseEntity<RcaResponse> analyzeRun(@Valid @RequestBody GitHubRunRequest request) {
    return ResponseEntity.ok(analyzer.analyze(request.runUrl()));
  }
}
