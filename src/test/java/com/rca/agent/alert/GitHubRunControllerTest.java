package com.rca.agent.alert;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.rca.agent.model.RcaResponse;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(GitHubRunController.class)
class GitHubRunControllerTest {

  private static final String URL = "https://github.com/acme/shop/actions/runs/7";

  @Autowired private MockMvc mockMvc;

  @MockitoBean private GitHubRunAnalyzer analyzer;

  private void expectStatus(String body, int status, String code) throws Exception {
    var result =
        mockMvc
            .perform(
                post("/api/v1/rca/analyze/github-run")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
            .andExpect(status().is(status));
    if (code != null) result.andExpect(jsonPath("$.code").value(code));
  }

  @Test
  void returnsAnalysis() throws Exception {
    when(analyzer.analyze(URL))
        .thenReturn(
            new RcaResponse(
                "Pool exhausted",
                "HIGH",
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                Instant.now()));

    mockMvc
        .perform(
            post("/api/v1/rca/analyze/github-run")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"runUrl\":\"" + URL + "\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.rootCause").value("Pool exhausted"));
  }

  @Test
  void mapsRefusalsToStatuses() throws Exception {
    String body = "{\"runUrl\":\"" + URL + "\"}";
    when(analyzer.analyze(URL))
        .thenThrow(new GitHubRunException(GitHubRunException.Reason.DID_NOT_FAIL, "ok run"))
        .thenThrow(new GitHubRunException(GitHubRunException.Reason.NOT_FINISHED, "running"))
        .thenThrow(new GitHubRunException(GitHubRunException.Reason.NOT_FOUND, "missing"))
        .thenThrow(new GitHubRunException(GitHubRunException.Reason.GITHUB_ERROR, "down"))
        .thenThrow(new IllegalArgumentException("bad link"));

    expectStatus(body, 409, "RunDidNotFail");
    expectStatus(body, 409, "RunNotFinished");
    expectStatus(body, 404, "RunNotFound");
    expectStatus(body, 502, "GitHubError");
    expectStatus(body, 400, "IllegalArgument");
  }

  @Test
  void blankLink_isRejected() throws Exception {
    expectStatus("{\"runUrl\":\" \"}", 400, null);
  }
}
