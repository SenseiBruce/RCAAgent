package com.rca.agent.history;

import com.rca.agent.alert.WebhookSignatures;
import com.rca.agent.config.RcaProperties;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * API over saved analyses.
 *
 * <ul>
 *   <li>{@code GET /api/v1/rca/analyses} — newest first, with optional {@code q}, {@code severity},
 *       {@code feedback}, {@code source}, {@code repo}, {@code commit} and {@code limit}
 *   <li>{@code GET /api/v1/rca/analyses/stats} — how many analyses were reviewed, and how many of
 *       those were right
 *   <li>{@code GET /api/v1/rca/analyses/export} — saved analyses as a CSV file, with the list's
 *       filters plus {@code days}
 *   <li>{@code GET /api/v1/rca/analyses/trends} — incidents per day and severity, files that keep
 *       coming up, and incidents that keep coming back, with optional {@code days} and {@code tz}
 *   <li>{@code GET /api/v1/rca/analyses/{id}} — one saved analysis in full
 *   <li>{@code DELETE /api/v1/rca/analyses/{id}} — delete a saved analysis; needs {@code
 *       Authorization: Bearer <RCA_HISTORY_DELETE_TOKEN>}, and is off while that token is unset
 *   <li>{@code GET /api/v1/rca/analyses/{id}/similar} — saved analyses that read like it
 *   <li>{@code GET /api/v1/rca/analyses/{id}/postmortem} — a Markdown postmortem draft
 *   <li>{@code POST /api/v1/rca/analyses/{id}/postmortem/issue} — open that draft as a GitHub issue
 *   <li>{@code PUT /api/v1/rca/analyses/{id}/feedback} — review an analysis
 *   <li>{@code DELETE /api/v1/rca/analyses/{id}/feedback} — remove its review
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/rca/analyses")
public class HistoryController {

  private static final MediaType MARKDOWN =
      new MediaType("text", "markdown", StandardCharsets.UTF_8);
  private static final MediaType CSV = new MediaType("text", "csv", StandardCharsets.UTF_8);
  private static final int POSTMORTEM_SIMILAR = 3;

  private final AnalysisHistoryService history;
  private final PostmortemIssueService issues;
  private final RcaProperties properties;

  public HistoryController(
      AnalysisHistoryService history, PostmortemIssueService issues, RcaProperties properties) {
    this.history = history;
    this.issues = issues;
    this.properties = properties;
  }

  /**
   * Lists saved analyses, newest first.
   *
   * @param q optional text to find in the issue description or root cause
   * @param severity optional severity filter, such as {@code HIGH}
   * @param feedback optional review filter: {@code correct}, {@code partial}, {@code wrong}, {@code
   *     reviewed} or {@code none}
   * @param source optional: what started the analysis, such as {@code sentry} or {@code chat}
   * @param repo optional text to find in the analysis's repository, such as {@code acme/shop}
   * @param commit optional commit hash, or its first 4 or more hex digits, that the analysis named
   *     as a suspect or related commit
   * @param limit page size (1 to 100, default 20)
   * @return matching analyses as summaries
   */
  @GetMapping
  public ResponseEntity<List<AnalysisSummary>> list(
      @RequestParam(required = false) String q,
      @RequestParam(required = false) String severity,
      @RequestParam(required = false) String feedback,
      @RequestParam(required = false) String source,
      @RequestParam(required = false) String repo,
      @RequestParam(required = false) String commit,
      @RequestParam(defaultValue = "20") int limit) {
    AnalysisFilter filter = new AnalysisFilter(q, severity, feedback, source, repo, commit);
    return ResponseEntity.ok(history.search(filter, limit));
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
   * Adds up recent incidents: counts per day, severity and source, the files that keep coming up,
   * and incidents that keep coming back.
   *
   * @param days days to cover, up to and including today (1 to 90)
   * @param tz time zone the days are counted in, such as {@code Asia/Kolkata}; UTC by default
   * @return the trends
   */
  @GetMapping("/trends")
  public ResponseEntity<IncidentTrends> trends(
      @RequestParam(defaultValue = "14") int days, @RequestParam(required = false) String tz) {
    ZoneId zone;
    try {
      zone = tz == null || tz.isBlank() ? ZoneOffset.UTC : ZoneId.of(tz.trim());
    } catch (DateTimeException e) {
      throw new IllegalArgumentException("Unknown time zone: " + tz);
    }
    return ResponseEntity.ok(history.trends(days, zone));
  }

  /**
   * Exports saved analyses as a CSV file, newest first, for spreadsheets and incident reviews.
   *
   * @param q optional text to find in the issue description or root cause
   * @param severity optional severity filter, such as {@code HIGH}
   * @param feedback optional review filter, as for the list
   * @param source optional source, as for the list
   * @param repo optional repository text, as for the list
   * @param commit optional commit hash, as for the list
   * @param days optional: only analyses saved in the last this many days (1 to 3650)
   * @param limit most rows (1 to 10000, default 1000)
   * @return the CSV, as a download
   */
  @GetMapping("/export")
  public ResponseEntity<String> export(
      @RequestParam(required = false) String q,
      @RequestParam(required = false) String severity,
      @RequestParam(required = false) String feedback,
      @RequestParam(required = false) String source,
      @RequestParam(required = false) String repo,
      @RequestParam(required = false) String commit,
      @RequestParam(required = false) Integer days,
      @RequestParam(defaultValue = "1000") int limit) {
    AnalysisFilter filter = new AnalysisFilter(q, severity, feedback, source, repo, commit);
    List<AnalysisRecord> records = history.export(filter, days, limit);
    ContentDisposition disposition =
        ContentDisposition.attachment().filename(AnalysisCsv.fileName()).build();
    return ResponseEntity.ok()
        .contentType(CSV)
        .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
        .body(AnalysisCsv.render(records));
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
   * Deletes a saved analysis, for example one that holds something that shouldn't be kept. The
   * token is checked before the id, so a caller without it can't learn which ids exist.
   *
   * @param id the analysis id
   * @param authorization {@code Bearer <RCA_HISTORY_DELETE_TOKEN>}
   * @return 204 once it is deleted
   * @throws DeleteNotAllowedException when no delete token is configured (403), or the request
   *     doesn't carry it (401)
   */
  @DeleteMapping("/{id}")
  public ResponseEntity<Void> delete(
      @PathVariable String id,
      @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
    checkDeleteToken(authorization);
    if (!history.remove(id)) throw new AnalysisNotFoundException(id);
    return ResponseEntity.noContent().build();
  }

  private void checkDeleteToken(String authorization) {
    String token = properties.getHistory().getDeleteToken();
    if (token == null || token.isBlank()) {
      throw new DeleteNotAllowedException(
          DeleteNotAllowedException.Reason.DISABLED,
          "Deleting analyses is off; set RCA_HISTORY_DELETE_TOKEN to turn it on");
    }
    if (!WebhookSignatures.verifyBearer(token.trim(), authorization)) {
      throw new DeleteNotAllowedException(
          DeleteNotAllowedException.Reason.UNAUTHORIZED,
          "Send the delete token as Authorization: Bearer <token>");
    }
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
   * Returns a Markdown postmortem draft of a saved analysis, with up to three similar past
   * incidents.
   *
   * @param id the analysis id
   * @param download when {@code true}, ask the browser to save it as a file
   * @return the postmortem as {@code text/markdown}
   */
  @GetMapping("/{id}/postmortem")
  public ResponseEntity<String> postmortem(
      @PathVariable String id, @RequestParam(defaultValue = "false") boolean download) {
    AnalysisRecord record = history.find(id).orElseThrow(() -> new AnalysisNotFoundException(id));
    List<SimilarAnalysis> similar = history.similarTo(id, POSTMORTEM_SIMILAR).orElse(List.of());
    ResponseEntity.BodyBuilder response = ResponseEntity.ok().contentType(MARKDOWN);
    if (download) {
      ContentDisposition disposition =
          ContentDisposition.attachment().filename(PostmortemRenderer.fileName(record)).build();
      response.header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString());
    }
    return response.body(PostmortemRenderer.render(record, similar));
  }

  /**
   * Opens the postmortem draft of a saved analysis as a GitHub issue, or returns the issue it was
   * already opened as in that repository.
   *
   * @param id the analysis id
   * @param token the caller's GitHub token; without it, {@code GITHUB_TOKEN} is used for the
   *     analysis's own repository only
   * @param request optional repository, {@code owner/name} or a URL
   * @return 201 with the new issue, or 200 with the existing one
   */
  @PostMapping("/{id}/postmortem/issue")
  public ResponseEntity<PostmortemIssue> postmortemIssue(
      @PathVariable String id,
      @RequestHeader(value = "X-GitHub-Token", required = false) String token,
      @Valid @RequestBody(required = false) PostmortemIssueRequest request) {
    String repo = request == null ? null : request.repo();
    PostmortemIssueService.Outcome outcome =
        issues.open(id, repo, token).orElseThrow(() -> new AnalysisNotFoundException(id));
    return ResponseEntity.status(outcome.created() ? HttpStatus.CREATED : HttpStatus.OK)
        .body(outcome.issue());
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
