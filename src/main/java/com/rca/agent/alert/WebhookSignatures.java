package com.rca.agent.alert;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** HMAC-SHA256 checks for signed webhook bodies, compared in constant time. */
public final class WebhookSignatures {

  private static final String HMAC = "HmacSHA256";
  private static final String GITHUB_PREFIX = "sha256=";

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

  private static boolean matches(String secret, byte[] body, String givenHex) {
    if (secret == null || secret.isEmpty() || body == null || givenHex == null) return false;
    byte[] expected = hmacHex(secret, body).getBytes(StandardCharsets.US_ASCII);
    byte[] given = givenHex.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII);
    return MessageDigest.isEqual(expected, given);
  }
}
