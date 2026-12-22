package com.rca.agent.alert;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class WebhookSignaturesTest {

  private static final byte[] BODY = "Hello, World!".getBytes(StandardCharsets.UTF_8);

  @Test
  void hmacHex_matchesGitHubDocumentedExample() {
    // Example from GitHub's "Validating webhook deliveries" docs.
    assertThat(WebhookSignatures.hmacHex("It's a Secret to Everybody", BODY))
        .isEqualTo("757107ea0eb2509fc211221cce984b8a37570b6d7586c22c46f4379c8b043e17");
  }

  @Test
  void verifyGitHub_acceptsCorrectSignature() {
    String header = "sha256=" + WebhookSignatures.hmacHex("s3cret", BODY);
    assertThat(WebhookSignatures.verifyGitHub("s3cret", BODY, header)).isTrue();
  }

  @Test
  void verifyGitHub_rejectsWrongMissingOrMalformed() {
    String good = WebhookSignatures.hmacHex("s3cret", BODY);
    assertThat(WebhookSignatures.verifyGitHub("other", BODY, "sha256=" + good)).isFalse();
    assertThat(WebhookSignatures.verifyGitHub("s3cret", BODY, good)).isFalse();
    assertThat(WebhookSignatures.verifyGitHub("s3cret", BODY, null)).isFalse();
    assertThat(WebhookSignatures.verifyGitHub("s3cret", "changed".getBytes(), "sha256=" + good))
        .isFalse();
    assertThat(WebhookSignatures.verifyGitHub("", BODY, "sha256=" + good)).isFalse();
  }

  @Test
  void verifyPagerDuty_acceptsAnyOfSeveralV1Signatures() {
    String hex = WebhookSignatures.hmacHex("pd", BODY);
    assertThat(WebhookSignatures.verifyPagerDuty("pd", BODY, "v1=" + hex)).isTrue();
    assertThat(WebhookSignatures.verifyPagerDuty("pd", BODY, "v1=ab12,v1=" + hex)).isTrue();
    assertThat(WebhookSignatures.verifyPagerDuty("pd", BODY, "v1=ab12")).isFalse();
    assertThat(WebhookSignatures.verifyPagerDuty("pd", BODY, hex)).isFalse();
    assertThat(WebhookSignatures.verifyPagerDuty("pd", BODY, "v2=" + hex)).isFalse();
    assertThat(WebhookSignatures.verifyPagerDuty("pd", BODY, null)).isFalse();
    assertThat(WebhookSignatures.verifyPagerDuty("", BODY, "v1=" + hex)).isFalse();
  }

  @Test
  void verifySentry_acceptsBareHexInAnyCase() {
    String hex = WebhookSignatures.hmacHex("client-secret", BODY);
    assertThat(WebhookSignatures.verifySentry("client-secret", BODY, hex)).isTrue();
    assertThat(WebhookSignatures.verifySentry("client-secret", BODY, hex.toUpperCase())).isTrue();
    assertThat(WebhookSignatures.verifySentry("client-secret", BODY, "abc")).isFalse();
    assertThat(WebhookSignatures.verifySentry(null, BODY, hex)).isFalse();
    assertThat(WebhookSignatures.verifySentry("client-secret", null, hex)).isFalse();
  }

  @Test
  void verifyBearer_matchesSchemeInAnyCaseAndExactToken() {
    assertThat(WebhookSignatures.verifyBearer("tok", "Bearer tok")).isTrue();
    assertThat(WebhookSignatures.verifyBearer("tok", "  bearer   tok ")).isTrue();
    assertThat(WebhookSignatures.verifyBearer("tok", "Bearer tok2")).isFalse();
    assertThat(WebhookSignatures.verifyBearer("tok", "Basic tok")).isFalse();
    assertThat(WebhookSignatures.verifyBearer("tok", "tok")).isFalse();
    assertThat(WebhookSignatures.verifyBearer("tok", "Bear")).isFalse();
    assertThat(WebhookSignatures.verifyBearer("tok", null)).isFalse();
    assertThat(WebhookSignatures.verifyBearer("", "Bearer ")).isFalse();
    assertThat(WebhookSignatures.verifyBearer(null, "Bearer x")).isFalse();
  }

  @Test
  void verifyToken_matchesTheExactToken() {
    assertThat(WebhookSignatures.verifyToken("tok", "tok")).isTrue();
    assertThat(WebhookSignatures.verifyToken("tok", " tok ")).isTrue();
    assertThat(WebhookSignatures.verifyToken("tok", "tok2")).isFalse();
    assertThat(WebhookSignatures.verifyToken("tok", "Bearer tok")).isFalse();
    assertThat(WebhookSignatures.verifyToken("tok", null)).isFalse();
    assertThat(WebhookSignatures.verifyToken("", "")).isFalse();
    assertThat(WebhookSignatures.verifyToken(null, "x")).isFalse();
  }
}
