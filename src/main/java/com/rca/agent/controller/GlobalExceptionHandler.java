package com.rca.agent.controller;

import com.rca.agent.alert.GitHubRunException;
import com.rca.agent.eval.EvalDisabledException;
import com.rca.agent.eval.EvalRunNotFoundException;
import com.rca.agent.eval.EvalRunningException;
import com.rca.agent.eval.UnknownEvalCaseException;
import com.rca.agent.fix.AutoFixException;
import com.rca.agent.history.AnalysisNotFoundException;
import com.rca.agent.history.DeleteNotAllowedException;
import com.rca.agent.history.PostmortemIssueException;
import com.rca.agent.service.RcaException;
import java.time.Instant;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * Global exception handler providing consistent error responses across all controllers.
 *
 * <p>Maps exceptions to appropriate HTTP status codes and returns structured error payloads
 * containing a message and timestamp.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

  @ExceptionHandler(MethodArgumentNotValidException.class)
  public ResponseEntity<Map<String, Object>> handleValidation(MethodArgumentNotValidException ex) {
    String message =
        ex.getBindingResult().getFieldErrors().stream()
            .map(e -> e.getField() + ": " + e.getDefaultMessage())
            .reduce((a, b) -> a + "; " + b)
            .orElse("Validation failed");
    return ResponseEntity.badRequest().body(errorBody(message, "ValidationFailed"));
  }

  @ExceptionHandler(HttpMessageNotReadableException.class)
  public ResponseEntity<Map<String, Object>> handleMalformedJson(
      HttpMessageNotReadableException ex) {
    return ResponseEntity.badRequest()
        .body(errorBody("Malformed JSON request body", "MalformedJson"));
  }

  @ExceptionHandler(MissingRequestHeaderException.class)
  public ResponseEntity<Map<String, Object>> handleMissingHeader(MissingRequestHeaderException ex) {
    return ResponseEntity.badRequest()
        .body(errorBody("Missing header: " + ex.getHeaderName(), "MissingHeader"));
  }

  @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
  public ResponseEntity<Map<String, Object>> handleUnsupportedMediaType(
      HttpMediaTypeNotSupportedException ex) {
    return ResponseEntity.badRequest()
        .body(errorBody("Unsupported content type", "UnsupportedMediaType"));
  }

  @ExceptionHandler(MethodArgumentTypeMismatchException.class)
  public ResponseEntity<Map<String, Object>> handleTypeMismatch(
      MethodArgumentTypeMismatchException ex) {
    return ResponseEntity.badRequest()
        .body(errorBody("Invalid value for parameter: " + ex.getName(), "InvalidParameter"));
  }

  @ExceptionHandler(IllegalArgumentException.class)
  public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException ex) {
    return ResponseEntity.badRequest().body(errorBody(ex.getMessage(), "IllegalArgument"));
  }

  @ExceptionHandler(RcaException.class)
  public ResponseEntity<Map<String, Object>> handleRca(RcaException ex) {
    log.warn("RCA failed: {}", ex.getMessage());
    return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
        .body(errorBody(ex.getMessage(), ex.getClass().getSimpleName()));
  }

  @ExceptionHandler(AutoFixException.class)
  public ResponseEntity<Map<String, Object>> handleAutoFix(AutoFixException ex) {
    log.warn("Auto-fix failed: {}", ex.getMessage());
    HttpStatus status =
        ex instanceof AutoFixException.UnsupportedPlatform
            ? HttpStatus.BAD_REQUEST
            : HttpStatus.UNPROCESSABLE_ENTITY;
    return ResponseEntity.status(status)
        .body(errorBody(ex.getMessage(), ex.getClass().getSimpleName()));
  }

  @ExceptionHandler(GitHubRunException.class)
  public ResponseEntity<Map<String, Object>> handleGitHubRun(GitHubRunException ex) {
    HttpStatus status =
        switch (ex.reason()) {
          case NOT_FOUND -> HttpStatus.NOT_FOUND;
          case NOT_FINISHED, DID_NOT_FAIL -> HttpStatus.CONFLICT;
          case GITHUB_ERROR -> HttpStatus.BAD_GATEWAY;
        };
    String error =
        switch (ex.reason()) {
          case NOT_FOUND -> "RunNotFound";
          case NOT_FINISHED -> "RunNotFinished";
          case DID_NOT_FAIL -> "RunDidNotFail";
          case GITHUB_ERROR -> "GitHubError";
        };
    return ResponseEntity.status(status).body(errorBody(ex.getMessage(), error));
  }

  @ExceptionHandler(PostmortemIssueException.class)
  public ResponseEntity<Map<String, Object>> handlePostmortemIssue(PostmortemIssueException ex) {
    log.warn("Postmortem issue not opened: {}", ex.getMessage());
    HttpStatus status =
        switch (ex.reason()) {
          case NO_TOKEN, NO_REPOSITORY -> HttpStatus.BAD_REQUEST;
          case REPOSITORY_NOT_ALLOWED -> HttpStatus.FORBIDDEN;
          case GITHUB_ERROR -> HttpStatus.BAD_GATEWAY;
        };
    String error =
        switch (ex.reason()) {
          case NO_TOKEN -> "GitHubTokenMissing";
          case NO_REPOSITORY -> "RepositoryMissing";
          case REPOSITORY_NOT_ALLOWED -> "RepositoryNotAllowed";
          case GITHUB_ERROR -> "GitHubError";
        };
    return ResponseEntity.status(status).body(errorBody(ex.getMessage(), error));
  }

  @ExceptionHandler(AnalysisNotFoundException.class)
  public ResponseEntity<Map<String, Object>> handleAnalysisNotFound(AnalysisNotFoundException ex) {
    return ResponseEntity.status(HttpStatus.NOT_FOUND)
        .body(errorBody(ex.getMessage(), "AnalysisNotFound"));
  }

  @ExceptionHandler(DeleteNotAllowedException.class)
  public ResponseEntity<Map<String, Object>> handleDeleteNotAllowed(DeleteNotAllowedException ex) {
    if (ex.reason() == DeleteNotAllowedException.Reason.DISABLED) {
      return ResponseEntity.status(HttpStatus.FORBIDDEN)
          .body(errorBody(ex.getMessage(), "DeleteDisabled"));
    }
    return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
        .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
        .body(errorBody(ex.getMessage(), "Unauthorized"));
  }

  @ExceptionHandler(EvalDisabledException.class)
  public ResponseEntity<Map<String, Object>> handleEvalDisabled(EvalDisabledException ex) {
    return ResponseEntity.status(HttpStatus.NOT_FOUND)
        .body(errorBody(ex.getMessage(), "EvalDisabled"));
  }

  @ExceptionHandler(EvalRunNotFoundException.class)
  public ResponseEntity<Map<String, Object>> handleEvalRunNotFound(EvalRunNotFoundException ex) {
    return ResponseEntity.status(HttpStatus.NOT_FOUND)
        .body(errorBody(ex.getMessage(), "EvalRunNotFound"));
  }

  @ExceptionHandler(EvalRunningException.class)
  public ResponseEntity<Map<String, Object>> handleEvalRunning(EvalRunningException ex) {
    return ResponseEntity.status(HttpStatus.CONFLICT)
        .body(errorBody(ex.getMessage(), "EvalRunning"));
  }

  @ExceptionHandler(UnknownEvalCaseException.class)
  public ResponseEntity<Map<String, Object>> handleUnknownEvalCase(UnknownEvalCaseException ex) {
    return ResponseEntity.status(HttpStatus.BAD_REQUEST)
        .body(errorBody(ex.getMessage(), "UnknownEvalCase"));
  }

  @ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException.class)
  public ResponseEntity<Map<String, Object>> handleNotFound(
      org.springframework.web.servlet.resource.NoResourceFoundException ex) {
    return ResponseEntity.status(HttpStatus.NOT_FOUND)
        .body(errorBody("Not found: " + ex.getResourcePath(), "NotFound"));
  }

  @ExceptionHandler(Exception.class)
  public ResponseEntity<Map<String, Object>> handleGeneral(Exception ex) {
    log.error("Unhandled exception", ex);
    return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
        .body(errorBody("Internal error: " + ex.getMessage(), "InternalError"));
  }

  private Map<String, Object> errorBody(String message) {
    return errorBody(message, "Error");
  }

  private Map<String, Object> errorBody(String message, String code) {
    return Map.of("error", message, "code", code, "timestamp", Instant.now().toString());
  }
}
