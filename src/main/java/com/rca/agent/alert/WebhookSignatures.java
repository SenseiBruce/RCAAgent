package com.rca.agent.alert;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * HMAC-SHA256 checks for signed webhook bodies, and bearer token checks, compared in constant time.
 */
public final class WebhookSignatures {

  private static final String HMAC = "HmacSHA256";
  private static final String GITHUB_PREFIX = "sha256=";
  private static final String BEARER = "Bearer ";
  private static final String PAGERDUTY_PREFIX = "v1=";

  private WebhookSignatures() {}

  /**
   * Checks GitHub's {@code X-Hub-Signature-256} header ({@code sha256=<hex>}).
   *
   * @param secret the webhook secret
   * @param body the raw request body
   * @param header the header value
   * @return whether the signature matches
   */
  public static boolean verifyGitHub(String secret, byte[] body, String header) {
    if (header == null || !header.startsWith(GITHUB_PREFIX)) return false;
    return matches(secret, body, header.substring(GITHUB_PREFIX.length()));
  }

  /**
   * Checks Sentry's {@code Sentry-Hook-Signature} header (bare hex).
   *
   * @param secret the integration's client secret
   * @param body the raw request body
   * @param header the header value
   * @return whether the signature matches
   */
  public static boolean verifySentry(String secret, byte[] body, String header) {
    return matches(secret, body, header);
  }

  /**
   * Checks PagerDuty's {@code X-PagerDuty-Signature} header: one or more comma-separated {@code
   * v1=<hex>} signatures, more than one while a secret is being rotated. Any match is enough.
   *
   * @param secret the webhook subscription's secret
   * @param body the raw request body
   * @param header the header value
   * @return whether a signature matches
   */
  public static boolean verifyPagerDuty(String secret, byte[] body, String header) {
    if (header == null) return false;
    for (String part : header.split(",")) {
      String trimmed = part.trim();
      if (trimmed.startsWith(PAGERDUTY_PREFIX)
          && matches(secret, body, trimmed.substring(PAGERDUTY_PREFIX.length()))) {
        return true;
      }
    }
    return false;
  }

  /**
   * Checks CircleCI's {@code circleci-signature} header: comma-separated {@code v1=<hex>}
   * signatures, any of which may match.
   *
   * @param secret the webhook's secret
   * @param body the raw request body
   * @param header the header value
   * @return whether a signature matches
   */
  public static boolean verifyCircleCi(String secret, byte[] body, String header) {
    return verifyPagerDuty(secret, body, header);
  }

  /**
   * Checks an {@code Authorization: Bearer <token>} header, as Alertmanager sends it.
   *
   * @param token the expected token
   * @param header the header value
   * @return whether the header carries that token
   */
  public static boolean verifyBearer(String token, String header) {
    if (token == null || token.isEmpty() || header == null) return false;
    String trimmed = header.trim();
    if (trimmed.length() < BEARER.length()
        || !trimmed.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
      return false;
    }
    byte[] given = digest(trimmed.substring(BEARER.length()).trim());
    return MessageDigest.isEqual(digest(token), given);
  }

  /**
   * Checks a header that carries the shared token as it is, as GitLab sends {@code X-Gitlab-Token}.
   *
   * @param token the expected token
   * @param header the header value
   * @return whether the header is that token
   */
  public static boolean verifyToken(String token, String header) {
    if (token == null || token.isEmpty() || header == null) return false;
    return MessageDigest.isEqual(digest(token), digest(header.trim()));
  }

  /** Hashes before comparing, so the comparison takes the same time whatever the lengths. */
  private static byte[] digest(String value) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }

  /**
   * Computes the hex HMAC-SHA256 of a body.
   *
   * @param secret the key
   * @param body the data
   * @return lower-case hex digest
   */
  public static String hmacHex(String secret, byte[] body) {
    try {
      Mac mac = Mac.getInstance(HMAC);
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC));
      return HexFormat.of().formatHex(mac.doFinal(body));
    } catch (NoSuchAlgorithmException | InvalidKeyException e) {
      throw new IllegalStateException("HMAC-SHA256 unavailable", e);
    }
  }

  /**
   * Checks a token sent as it is, in a header or on the URL, for senders that can't add a bearer
   * header.
   *
   * @param token the expected token
   * @param given the token that was sent
   * @return whether they match
   */
  public static boolean verifyToken(String token, String given) {
    if (token == null || token.isEmpty() || given == null || given.isBlank()) return false;
    return MessageDigest.isEqual(digest(token), digest(given.trim()));
  }

  private static boolean matches(String secret, byte[] body, String givenHex) {
    if (secret == null || secret.isEmpty() || body == null || givenHex == null) return false;
    byte[] expected = hmacHex(secret, body).getBytes(StandardCharsets.US_ASCII);
    byte[] given = givenHex.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII);
    return MessageDigest.isEqual(expected, given);
  }
}
