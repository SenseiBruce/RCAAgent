package com.rca.agent.alert;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Asks for an analysis of a GitHub Actions run.
 *
 * @param runUrl the run's link, such as {@code https://github.com/owner/repo/actions/runs/123}
 */
public record GitHubRunRequest(@NotBlank @Size(max = 500) String runUrl) {}
