package com.rca.agent.history;

import com.rca.agent.model.RcaResponse;
import java.time.Instant;

/**
 * One saved analysis. Raw log content is never stored, only the request's description and repo.
 *
 * @param id unique id (UUID)
 * @param source what started the analysis, such as {@code api}, {@code chat} or a webhook name
 * @param createdAt when the analysis was saved
 * @param issueDescription the issue description from the request
 * @param repoPath the repository path or URL from the request, if any
 * @param branch the branch from the request, if any
 * @param result the full analysis result
 */
public record AnalysisRecord(
    String id,
    String source,
    Instant createdAt,
    String issueDescription,
    String repoPath,
    String branch,
    RcaResponse result) {}
