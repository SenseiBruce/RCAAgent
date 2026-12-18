package com.rca.agent.history;

import jakarta.validation.constraints.Size;

/**
 * Where to open a postmortem issue.
 *
 * @param repo {@code owner/name} or a GitHub repository URL; the analysis's repository when blank
 */
public record PostmortemIssueRequest(@Size(max = 300) String repo) {}
