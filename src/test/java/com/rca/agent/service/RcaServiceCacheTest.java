package com.rca.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.rca.agent.analyzer.code.CodeContextService;
import com.rca.agent.analyzer.git.GitAnalyzerService;
import com.rca.agent.analyzer.git.RepoResolver;
import com.rca.agent.analyzer.log.LogAnalyzerService;
import com.rca.agent.config.RcaProperties.HistoryProperties;
import com.rca.agent.history.AnalysisHistoryService;
import com.rca.agent.llm.LlmProvider;
import com.rca.agent.model.RcaRequest;
import com.rca.agent.model.RcaResponse;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class RcaServiceCacheTest {

  private static final RcaRequest REQUEST =
      new RcaRequest("Orders API returns 500", null, null, null, null, null);

  @Mock private LogAnalyzerService logAnalyzer;
  @Mock private GitAnalyzerService gitAnalyzer;
  @Mock private CodeContextService codeContext;
  @Mock private RepoResolver repoResolver;
  @Mock private PromptService promptService;
  @Mock private LlmProvider llmProvider;

  private AnalysisHistoryService history;
  private RcaService rcaService;

  @BeforeEach
  void setUp() {
    history = new AnalysisHistoryService(new HistoryProperties(), Clock.systemUTC());
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    AnalysisCache cache = new AnalysisCache(Duration.ofMinutes(10), 100, Clock.systemUTC(), meters);
    rcaService =
        new RcaService(
            logAnalyzer,
            gitAnalyzer,
            codeContext,
            repoResolver,
            promptService,
            llmProvider,
            history,
            meters,
            cache);
    lenient().when(promptService.renderRcaPrompt(any())).thenReturn("rendered prompt");
    lenient().when(logAnalyzer.redactForLlm(any())).thenAnswer(i -> i.getArgument(0));
    lenient().when(llmProvider.name()).thenReturn("test");
    lenient()
        .when(llmProvider.analyze(anyString()))
        .thenReturn("{\"rootCause\":\"connection pool exhausted\",\"severity\":\"HIGH\"}");
  }

  @Test
  void theSameRequestTwiceCallsTheModelOnceAndSavesOneAnalysis() {
    RcaResponse first = rcaService.analyze(REQUEST, "api");
    RcaResponse second = rcaService.analyze(REQUEST, "chat");

    assertThat(second.analysisId()).isNotNull().isEqualTo(first.analysisId());
    assertThat(second.rootCause()).isEqualTo("connection pool exhausted");
    assertThat(history.size()).isEqualTo(1);
    verify(llmProvider, times(1)).analyze(anyString());
  }

  @Test
  void aDeletedAnalysisIsNotGivenAgain() {
    RcaResponse first = rcaService.analyze(REQUEST, "api");
    history.remove(first.analysisId());

    RcaResponse second = rcaService.analyze(REQUEST, "api");

    assertThat(second.analysisId()).isNotEqualTo(first.analysisId());
    assertThat(history.find(second.analysisId())).isPresent();
    verify(llmProvider, times(2)).analyze(anyString());
  }

  @Test
  void evaluationRunsAreNeverCached() {
    rcaService.analyzeWithoutSaving(REQUEST);
    rcaService.analyzeWithoutSaving(REQUEST);

    verify(llmProvider, times(2)).analyze(anyString());
  }

  @Test
  void theOldConstructorHasNoCache() {
    RcaService uncached =
        new RcaService(
            logAnalyzer,
            gitAnalyzer,
            codeContext,
            repoResolver,
            promptService,
            llmProvider,
            history,
            new SimpleMeterRegistry());

    uncached.analyze(REQUEST, "api");
    uncached.analyze(REQUEST, "api");

    verify(llmProvider, times(2)).analyze(anyString());
  }
}
