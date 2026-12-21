package com.rca.agent.analyzer.log;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class SecretRedactorTest {

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "postgres://app:Sup3rS3cret@db.internal:5432/orders"
            + " | postgres://[REDACTED:url-credentials]@db.internal:5432/orders",
        "clone https://ghp_abcdefghijklmnopqrstuvwxyz0123@github.com/acme/api.git"
            + " | clone https://[REDACTED:url-credentials]@github.com/acme/api.git",
        "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0In0.abcDEF123_-"
            + " | Authorization: Bearer [REDACTED:jwt]",
        "Authorization: Bearer abc123def456ghi789 | Authorization: Bearer [REDACTED:auth-header]",
        "aws key AKIAIOSFODNN7EXAMPLE used | aws key [REDACTED:aws-key] used",
        "slack xoxb-1234567890-abcdefghij failed | slack [REDACTED:slack-token] failed",
        "openai sk-proj-abcdefghijklmnopqrstuvwx12 rejected | openai [REDACTED:api-key] rejected",
        "stripe sk_live_abcdefghij1234 rejected | stripe [REDACTED:api-key] rejected",
        "password=hunter2 user=bob | password=[REDACTED:secret] user=bob",
        "X-Api-Key: 9f8e7d6c5b4a | X-Api-Key: [REDACTED:secret]",
        "aws_secret_access_key=wJalrXUtnFEMI/K7MDENG | aws_secret_access_key=[REDACTED:secret]",
        "GET /cb?access_token=abc123&state=xyz | GET /cb?access_token=[REDACTED:secret]&state=xyz",
        "token=ghp_abcdefghijklmnopqrstuvwxyz0123 | token=[REDACTED:github-token]"
      })
  void masksSecrets(String input, String expected) {
    SecretRedactor.Result result = SecretRedactor.redact(input);

    assertThat(result.text()).isEqualTo(expected);
    assertThat(result.count()).isEqualTo(1);
  }

  @Test
  void masksJsonValuesAndKeepsTheQuotes() {
    SecretRedactor.Result result =
        SecretRedactor.redact("{\"api_key\": \"abc123XYZ\", \"user\": \"bob\"}");

    assertThat(result.text()).isEqualTo("{\"api_key\": \"[REDACTED:secret]\", \"user\": \"bob\"}");
  }

  @Test
  void masksPrivateKeyBlocks() {
    String text =
        "key:\n-----BEGIN RSA PRIVATE KEY-----\nMIIEow\nabc\n-----END RSA PRIVATE KEY-----";

    assertThat(SecretRedactor.redact(text).text()).isEqualTo("key:\n[REDACTED:private-key]");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Bearer authentication required",
        "Basic authentication failed for user bob",
        "Invalid token: expired",
        "max_tokens=4096 temperature=0.2",
        "java.lang.NullPointerException: getPasswordHash() is null",
        "    at com.acme.auth.PasswordPolicy.isExpired(PasswordPolicy.java:31)",
        "    at com.acme.TokenService.refresh(TokenService.java:42)",
        "password=null secret=${DB_SECRET} token=****",
        "task-runner-abcdefghijklmnopqrstuvwxyz finished",
        "mail from bob@example.com"
      })
  void leavesOrdinaryTextAlone(String text) {
    SecretRedactor.Result result = SecretRedactor.redact(text);

    assertThat(result.text()).isEqualTo(text);
    assertThat(result.count()).isZero();
  }

  @Test
  void countsEverySecret() {
    SecretRedactor.Result result =
        SecretRedactor.redact("password=hunter2 then AKIAIOSFODNN7EXAMPLE and api_key=x9");

    assertThat(result.count()).isEqualTo(3);
  }

  @Test
  void nullAndEmptyPassThrough() {
    assertThat(SecretRedactor.redact(null).text()).isNull();
    assertThat(SecretRedactor.redact("").text()).isEmpty();
  }
}
