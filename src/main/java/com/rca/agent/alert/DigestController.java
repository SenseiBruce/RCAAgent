package com.rca.agent.alert;

import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.ZoneId;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/v1/rca/analyses/digest} — the incident digest that {@code SLACK_DIGEST_CRON}
 * posts to Slack and Teams, to preview it or post it elsewhere.
 */
@RestController
@RequestMapping("/api/v1/rca/analyses/digest")
public class DigestController {

  private static final MediaType TEXT = new MediaType("text", "plain", StandardCharsets.UTF_8);

  private final SlackDigest digest;

  public DigestController(SlackDigest digest) {
    this.digest = digest;
  }

  /**
   * Returns the digest in Slack's text format, or as the Adaptive Card that Teams is sent.
   *
   * @param days days to cover, up to and including today (1 to 90, default 7)
   * @param tz time zone the days are counted in; {@code SLACK_DIGEST_ZONE} by default
   * @param format {@code slack} (default) for {@code text/plain}, or {@code teams} for the card as
   *     JSON
   * @return the digest
   */
  @GetMapping
  public ResponseEntity<String> digest(
      @RequestParam(defaultValue = "7") int days,
      @RequestParam(required = false) String tz,
      @RequestParam(defaultValue = "slack") String format) {
    ZoneId zone;
    try {
      zone = tz == null || tz.isBlank() ? digest.zone() : ZoneId.of(tz.strip());
    } catch (DateTimeException e) {
      throw new IllegalArgumentException("Unknown time zone: " + tz);
    }
    if (format.equalsIgnoreCase("teams")) {
      return ResponseEntity.ok()
          .contentType(MediaType.APPLICATION_JSON)
          .body(digest.renderTeams(days, zone));
    }
    if (!format.equalsIgnoreCase("slack")) {
      throw new IllegalArgumentException("format must be slack or teams");
    }
    return ResponseEntity.ok().contentType(TEXT).body(digest.render(days, zone));
  }
}
