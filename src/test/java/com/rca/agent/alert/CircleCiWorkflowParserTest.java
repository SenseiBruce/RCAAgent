package com.rca.agent.alert;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

class CircleCiWorkflowParserTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  static String payload(String type, String status) {
    return """
        {
          "type": "%s",
          "id": "3888f21b-eaa7-38e3-8f3d-75a63bba8895",
          "happened_at": "2026-12-22T10:00:00.000Z",
          "webhook": {"id": "cf8c4fdd-0587-4da1-b4ca-4846e9640af9", "name": "rca-agent"},
          "project": {"id": "84996744", "name": "shop", "slug": "gh/acme/shop"},
          "organization": {"id": "f22b6566-597d-46d5-ba74-99ef5bb3d85c", "name": "acme"},
          "workflow": {
            "id": "fda08377-fe7e-46b1-8992-3a7aaecac9c3",
            "name": "build-and-test",
            "created_at": "2026-12-22T09:50:00.000Z",
            "stopped_at": "2026-12-22T10:00:00.000Z",
            "url": "https://app.circleci.com/pipelines/github/acme/shop/130/workflows/fda08377",
            "status": "%s"
          },
          "pipeline": {
            "id": "1285fe1d-d3a6-44fc-8886-8979558254c4",
            "number": 130,
            "created_at": "2026-12-22T09:49:55.000Z",
            "trigger": {"type": "webhook"},
            "vcs": {
              "provider_name": "github",
              "origin_repository_url": "https://github.com/acme/shop",
              "target_repository_url": "https://github.com/acme/shop",
              "revision": "1dc6aa69429bff4806ad6afe58d3d8f57e25973e",
              "commit": {"subject": "Retry payment calls\\n\\nAlso log the attempt", "body": ""},
              "branch": "feature/retry"
            }
          }
        }
        """
        .formatted(type, status);
  }

  private static JsonNode json(String s) throws Exception {
    return MAPPER.readTree(s);
  }

  private static ObjectNode failed() throws Exception {
    return (ObjectNode) json(payload("workflow-completed", "failed"));
  }

  @Test
  void failedWorkflow_becomesAlert() throws Exception {
    AlertEvent event = CircleCiWorkflowParser.parse(failed(), null, null).orElseThrow();

    assertThat(event.source()).isEqualTo("circleci");
    assertThat(event.issueDescription())
        .isEqualTo(
            "CircleCI workflow 'build-and-test' failed in acme/shop on branch feature/retry"
                + " (pipeline #130, commit 1dc6aa69): Retry payment calls");
    assertThat(event.repo()).isEqualTo("https://github.com/acme/shop");
    assertThat(event.branch()).isEqualTo("feature/retry");
    assertThat(event.timeWindow()).isEqualTo("2026-12-21T09:50:00Z to 2026-12-22T10:00:00Z");
    assertThat(event.link())
        .isEqualTo("https://app.circleci.com/pipelines/github/acme/shop/130/workflows/fda08377");
    assertThat(event.logContent()).isNull();
    assertThat(event.workflowRun()).isNull();
    assertThat(event.fingerprint())
        .isEqualTo("circleci|gh/acme/shop|build-and-test|1dc6aa69429bff4806ad6afe58d3d8f57e25973e");
  }

  @Test
  void erroredWorkflow_becomesAlert() throws Exception {
    AlertEvent event =
        CircleCiWorkflowParser.parse(json(payload("workflow-completed", "error")), null, null)
            .orElseThrow();

    assertThat(event.issueDescription()).startsWith("CircleCI workflow 'build-and-test' errored");
  }

  @Test
  void passingCanceledAndOtherEvents_areIgnored() throws Exception {
    for (String status : new String[] {"success", "canceled", "unauthorized", "on_hold"}) {
      JsonNode node = json(payload("workflow-completed", status));
      assertThat(CircleCiWorkflowParser.parse(node, null, null)).as(status).isEmpty();
    }
    assertThat(CircleCiWorkflowParser.parse(json(payload("job-completed", "failed")), null, null))
        .isEmpty();
  }

  @Test
  void overrideRepoWins_andFallbackIsUsedWithoutAnHttpsRepository() throws Exception {
    String mirror = "https://git.example.com/mirror/shop.git";
    assertThat(CircleCiWorkflowParser.parse(failed(), mirror, null).orElseThrow().repo())
        .isEqualTo(mirror);

    ObjectNode node = failed();
    ObjectNode vcs = (ObjectNode) node.path("pipeline").path("vcs");
    vcs.put("origin_repository_url", "git@github.com:acme/shop.git");
    vcs.put("target_repository_url", "git@github.com:acme/shop.git");
    String fallback = "https://github.com/acme/monorepo.git";
    assertThat(CircleCiWorkflowParser.parse(node, null, fallback).orElseThrow().repo())
        .isEqualTo(fallback);
  }

  @Test
  void forkPipelines_readTheForksCode() throws Exception {
    ObjectNode node = failed();
    ObjectNode vcs = (ObjectNode) node.path("pipeline").path("vcs");
    vcs.put("origin_repository_url", "https://github.com/contributor/shop");

    AlertEvent event = CircleCiWorkflowParser.parse(node, null, null).orElseThrow();

    assertThat(event.repo()).isEqualTo("https://github.com/contributor/shop");
  }

  @Test
  void tagPipelines_nameTheTag() throws Exception {
    ObjectNode node = failed();
    ObjectNode vcs = (ObjectNode) node.path("pipeline").path("vcs");
    vcs.remove("branch");
    vcs.put("tag", "v2.3.0");

    AlertEvent event = CircleCiWorkflowParser.parse(node, null, null).orElseThrow();

    assertThat(event.branch()).isNull();
    assertThat(event.issueDescription()).contains("on tag v2.3.0 (pipeline #130");
  }

  @Test
  void sparsePayload_stillDescribesTheFailure() throws Exception {
    JsonNode node =
        json(
            """
            {"type":"workflow-completed","workflow":{"name":"deploy","status":"failed"},
             "project":{"name":"shop"},"pipeline":{"id":"p-1"}}
            """);

    AlertEvent event = CircleCiWorkflowParser.parse(node, null, null).orElseThrow();

    assertThat(event.issueDescription()).isEqualTo("CircleCI workflow 'deploy' failed in shop");
    assertThat(event.repo()).isNull();
    assertThat(event.timeWindow()).isNull();
    assertThat(event.link()).isNull();
    assertThat(event.fingerprint()).isEqualTo("circleci||deploy|pipeline:p-1");
  }

  @Test
  void nonHttpsWorkflowLinks_areDropped() throws Exception {
    ObjectNode node = failed();
    ((ObjectNode) node.path("workflow")).put("url", "javascript:alert(1)");

    assertThat(CircleCiWorkflowParser.parse(node, null, null).orElseThrow().link()).isNull();
  }
}
