package com.rca.agent.history;

import java.time.Instant;

/**
 * A GitHub issue opened from an analysis's postmortem draft.
 *
 * @param repo the repository, as {@code owner/name}
 * @param number the issue number
 * @param url the issue's web address
 * @param createdAt when it was opened
 */
public record PostmortemIssue(String repo, int number, String url, Instant createdAt) {}
