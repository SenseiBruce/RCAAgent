package com.rca.agent.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.rca.agent.config.RcaProperties;
import com.rca.agent.config.RcaProperties.EvalProperties;
import com.rca.agent.llm.LlmProvider;
import com.rca.agent.model.RcaResponse;
import com.rca.agent.service.RcaException;
import com.rca.agent.service.RcaService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class EvalServiceTest {

  private static final Instant NOW = Instant.parse("2026-12-13T12:00:00Z");

  private final RcaService rcaService = mock(RcaService.class);
  private final LlmProvider llm = mock(LlmProvider.class);
  private EvalProperties properties;

  private static EvalCase evalCase(String id, String keyword) {
    return new EvalCase(
        id,
        "Title " + id,
        "Issue " + id,
        "2026-11-01T00:00:00Z ERROR [main] x - boom " + id,
        new EvalCase.Expectation(List.of("HIGH"), List.of(keyword), 1));
  }

  private static RcaResponse answer(String rootCause) {
    return new RcaResponse(
        rootCause, "HIGH", List.of(), List.of(), List.of(), List.of("Fix it"), NOW);
  }

  private EvalService service(List<EvalCase> cases) {
    return new EvalService(rcaService, llm, properties, cases, Clock.fixed(NOW, ZoneOffset.UTC));
  }

  @BeforeEach
  void setUp() {
    properties = new EvalProperties();
    properties.setEnabled(true);
    when(llm.name()).thenReturn("test-llm");
  }

  @Test
  void run_scoresEveryCaseWithoutSavingHistory() {
    when(rcaService.analyzeWithoutSaving(
            argThat(r -> r != null && r.issueDescription().endsWith("a"))))
        .thenReturn(answer("the pool ran out"));
    when(rcaService.analyzeWithoutSaving(
            argThat(r -> r != null && r.issueDescription().endsWith("b"))))
        .thenReturn(answer("unrelated"));

    EvalReport report = service(List.of(evalCase("a", "pool"), evalCase("b", "cert"))).run(null);

    assertThat(report.provider()).isEqualTo("test-llm");
    assertThat(report.startedAt()).isEqualTo(NOW);
    assertThat(report.total()).isEqualTo(2);
    assertThat(report.passed()).isEqualTo(1);
    assertThat(report.averageScore()).isEqualTo(0.75);
    assertThat(report.results()).extracting(EvalCaseResult::id).containsExactly("a", "b");
    verify(rcaService, never()).analyze(any(), any());
  }

  @Test
  void run_onlyNamedCases() {
    when(rcaService.analyzeWithoutSaving(any())).thenReturn(answer("cert expired"));

    EvalReport report =
        service(List.of(evalCase("a", "pool"), evalCase("b", "cert"))).run(List.of("b"));

    assertThat(report.results()).extracting(EvalCaseResult::id).containsExactly("b");
    assertThat(report.passed()).isEqualTo(1);
  }

  @Test
  void run_unknownCase_isRejected() {
    EvalService service = service(List.of(evalCase("a", "pool")));

    assertThatThrownBy(() -> service.run(List.of("a", "zzz")))
        .isInstanceOf(UnknownEvalCaseException.class)
        .hasMessageContaining("zzz");
  }

  @Test
  void run_failedAnalysis_scoresZeroAndKeepsGoing() {
    when(rcaService.analyzeWithoutSaving(
            argThat(r -> r != null && r.issueDescription().endsWith("a"))))
        .thenThrow(new RcaException.RepoResolutionFailed("repo", new RuntimeException()));
    when(rcaService.analyzeWithoutSaving(
            argThat(r -> r != null && r.issueDescription().endsWith("b"))))
        .thenReturn(answer("cert expired"));

    EvalReport report =
        service(List.of(evalCase("a", "pool"), evalCase("b", "cert"))).run(List.of());

    assertThat(report.results().get(0).error()).isEqualTo("RepoResolutionFailed");
    assertThat(report.results().get(0).score()).isZero();
    assertThat(report.results().get(1).passed()).isTrue();
  }

  @Test
  void run_whenDisabled_throws() {
    properties.setEnabled(false);

    assertThatThrownBy(() -> service(List.of(evalCase("a", "pool"))).run(null))
        .isInstanceOf(EvalDisabledException.class);
    verify(rcaService, never()).analyzeWithoutSaving(any());
  }

  @Test
  void run_whileAnotherRunIsInProgress_isRejectedAndLaterRunsWork() throws Exception {
    EvalService service = service(List.of(evalCase("a", "pool")));
    CountDownLatch inFirstRun = new CountDownLatch(1);
    CountDownLatch releaseFirstRun = new CountDownLatch(1);
    when(rcaService.analyzeWithoutSaving(any()))
        .thenAnswer(
            invocation -> {
              inFirstRun.countDown();
              releaseFirstRun.await(5, TimeUnit.SECONDS);
              return answer("the pool ran out");
            })
        .thenReturn(answer("the pool ran out"));

    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      Future<EvalReport> first = executor.submit(() -> service.run(null));
      assertThat(inFirstRun.await(5, TimeUnit.SECONDS)).isTrue();

      assertThatThrownBy(() -> service.run(null)).isInstanceOf(EvalRunningException.class);

      releaseFirstRun.countDown();
      assertThat(first.get(5, TimeUnit.SECONDS).passed()).isEqualTo(1);
      assertThat(service.run(null).passed()).isEqualTo(1);
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void run_afterAFailedRun_allowsTheNextOne() {
    EvalService service = service(List.of(evalCase("a", "pool")));

    assertThatThrownBy(() -> service.run(List.of("zzz")))
        .isInstanceOf(UnknownEvalCaseException.class);
    when(rcaService.analyzeWithoutSaving(any())).thenReturn(answer("the pool ran out"));

    assertThat(service.run(null).passed()).isEqualTo(1);
  }

  @Test
  void run_isSavedAndComparedWithThePreviousRun() {
    when(rcaService.analyzeWithoutSaving(any()))
        .thenReturn(answer("pool exhausted"))
        .thenReturn(answer("something else"));
    EvalService service = service(List.of(evalCase("a", "pool")));

    EvalReport first = service.run(null);
    EvalReport second = service.run(null);

    assertThat(first.id()).isNotBlank();
    assertThat(first.comparison()).isNull();
    assertThat(second.comparison().previousRunId()).isEqualTo(first.id());
    assertThat(second.comparison().newlyFailing()).containsExactly("a");
    assertThat(service.runs()).extracting(EvalReport::id).containsExactly(second.id(), first.id());
    assertThat(service.runById(first.id())).isEqualTo(first);
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> service.runById(java.util.UUID.randomUUID().toString()))
        .isInstanceOf(EvalRunNotFoundException.class);
    properties.setEnabled(false);
    org.assertj.core.api.Assertions.assertThatThrownBy(service::runs)
        .isInstanceOf(EvalDisabledException.class);
  }

  @Test
  void springConstructor_loadsBundledCases() {
    RcaProperties rcaProperties = new RcaProperties();

    EvalService service = new EvalService(rcaService, llm, rcaProperties);

    assertThat(service.isEnabled()).isFalse();
    assertThat(service.cases()).hasSizeGreaterThanOrEqualTo(10);
  }
}
