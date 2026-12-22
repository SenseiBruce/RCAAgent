# Changelog

## Unreleased

### Fixed

- Plain-text logs keep stack traces with the line that logged them: exception lines and frames used to become separate INFO entries stamped with the current time, so the prompt left them out and the time window stretched to now; Logback, Log4j and Python layouts (comma millis, offsets, level after a thread or logger) and level-first lines now parse, JSON stack trace fields are added to the message, and long traces are shortened in the prompt
- Blame of error locations now works for files named only by their name, as in Java stack traces; they are looked up in the repository first
- Chat no longer stores GitHub PATs in history or sends them to the LLM
- Chat auto-fix now reuses the last RCA recommendations and code snippets
- Frontend "Try again" retries the failed message instead of sending the chip text
- OWASP CI no longer fails every Dependabot PR for a missing NVD API key; job skips for Dependabot and when `NVD_API_KEY` is unset
- Terraform network module: default SG locked down, no subnet public-IP-by-default, ALB/ECS egress scoped (Checkov CKV_AWS_130/382, CKV2_AWS_12)

### Added

- `GET /api/v1/rca/status` shows how the service is set up (LLM provider and model and whether its key is set, history storage, alert webhooks and notification targets that are on, alert queue use) and lists settings that make analyses fail, such as a missing API key or a history directory that can't be written, with `ready` false while any remain; it holds no secrets, URLs or paths
- Prometheus metrics for every LLM call, whether from an analysis, the chat, a fix or an evaluation run: `rca_llm_requests_total` (tags `provider`, `outcome`, `error` class), `rca_llm_duration_seconds`, prompt and answer sizes in characters, and `rca_llm_in_flight` for calls waiting on the provider; prompts and answers themselves are never recorded
- Jenkins webhook (`/api/v1/rca/webhooks/jenkins`, Notification plugin JSON, `JENKINS_WEBHOOK_TOKEN` as `?token=` or a header): each finished FAILURE or UNSTABLE build starts an analysis of its own https repository and branch (`JENKINS_REPO_URL` overrides), with the build as a log line followed by the console lines the plugin sends; repeats on the same commit, and the plugin's second notice for a build, are skipped
- CircleCI webhook (`/api/v1/rca/webhooks/circleci`, signed with `CIRCLECI_WEBHOOK_SECRET`): each failed or errored workflow starts an analysis of the pipeline's repository and branch (the fork for fork pull requests, or `CIRCLECI_REPO_URL`), with a link back to the workflow in Slack posts; reruns on the same commit are skipped
- The same analysis request sent again within `RCA_ANALYSIS_CACHE_TTL` (default 10 minutes, `0` = off) gets the earlier answer and `analysisId` without a second LLM call or saved analysis; identical requests that arrive together share one analysis; hits and misses are in the `rca_analysis_cache_total` metric
- Analysis prompts are kept under `RCA_PROMPT_MAX_CHARS` characters (default 100000, `0` = no limit): the longest sections (logs, code, git history, past incidents) are shortened to fit, keeping their start and end with a note of how much was left out, so a huge log paste no longer makes the LLM provider reject the request
- More log formats: syslog (RFC 3164 and 5424), klog (Kubernetes components), logfmt (slog, logrus, go-kit), Kubernetes node log lines (`stdout F` / `stderr F`), Docker `json-file` records with their stack traces put back together, pino/bunyan numeric levels, epoch timestamps, `journalctl -o json`, Google Cloud `textPayload`, structlog and ECS `log.level`
- `RCA_RATE_LIMIT_PER_MINUTE` caps the requests that call the LLM (analyze, chat, auto-fix, GitHub run analysis) per client per minute; past it the service answers `429` with `Retry-After`; `RCA_RATE_LIMIT_TRUST_FORWARDED_FOR=true` counts clients behind a load balancer by `X-Forwarded-For`. Off by default
- Saved analyses can be filtered by `source` (what started them), `repo` (part of the repository path or URL) and `commit` (a hash or its first 4+ hex digits that the analysis named as a suspect or related commit), in `GET /api/v1/rca/analyses` and the CSV export, so you can list every incident a commit was blamed for
- The weekly incident digest is posted to Microsoft Teams too, as an Adaptive Card, when `TEAMS_WEBHOOK_URL` is set (on `SLACK_DIGEST_CRON`, with or without Slack); preview it with `GET /api/v1/rca/analyses/digest?format=teams`
- Microsoft Teams posts of alert results (`TEAMS_WEBHOOK_URL`, a Teams Workflows or incoming webhook): an Adaptive Card with the issue, severity, root cause, first step and past incidents that read alike, with buttons to the alert and the postmortem draft; failed analyses are posted with their reason
- GitLab CI pipeline webhook (`/api/v1/rca/webhooks/gitlab`, `GITLAB_WEBHOOK_TOKEN` checked against `X-Gitlab-Token`): each failed pipeline starts an analysis of its project and branch, with the pipeline and every failed job (stage, failure reason, runner) as log lines; retries and repeat failures of the same commit are skipped
- Chat: after an analysis that reads like a saved past incident, a "🕘 Seen before?" suggested reply lists up to 3 such incidents with their date, root cause then, review and id, from the history and without a model call
- Saved analyses are masked for secrets with the same rules as the prompt (API keys, passwords, JWTs, private keys, URL credentials) in the issue description, repository, root cause, evidence, recommendations and review notes; before, only GitHub tokens and URL credentials were; `RCA_REDACT_SECRETS=false` keeps the old masking
- Chat messages are masked for secrets too (API keys, tokens, passwords, connection strings in pasted logs) before they are kept in the conversation and sent to the LLM; `RCA_REDACT_SECRETS=false` turns it off with the rest
- `GET /api/v1/rca/analyses/export` downloads saved analyses as CSV (the list's filters plus `days`, up to 10000 rows) for spreadsheets and incident reviews; fields that a spreadsheet would run as a formula get a leading `'`
- Secrets in logs and the issue description (API keys, tokens, passwords, JWTs, private keys, credentials in URLs) are masked as `[REDACTED:<kind>]` before they are sent to the LLM or written to this service's log; `RCA_REDACT_SECRETS=false` turns it off
- `RCA_HISTORY_MAX_AGE` deletes saved analyses older than a set age (on startup, on save and hourly), and `DELETE /api/v1/rca/analyses/{id}` deletes one analysis; it needs `RCA_HISTORY_DELETE_TOKEN` as a bearer token and is off while that is unset
- Weekly incident digest to Slack on `SLACK_DIGEST_CRON` (counts by severity and source, incidents that keep coming back, files that keep coming up); preview it at `GET /api/v1/rca/analyses/digest`
- Web app: suspect commits, with why each is a suspect, under "Suspect changes" in the chat's result card (and its Markdown copy) and in Past analyses; the chat API's `rca` card carries them as `suspects` (bundled frontend not rebuilt yet)
- `POST /api/v1/rca/analyses/{id}/postmortem/issue` opens a saved analysis's postmortem draft as a GitHub issue and remembers it per repository (`postmortemIssues` on the analysis), so asking again returns the same issue; the caller's `X-GitHub-Token` can target any repository, the service's `GITHUB_TOKEN` only the analysis's own repository or `GIT_REPO_URL`
- Opsgenie webhook (`/api/v1/rca/webhooks/opsgenie`, `OPSGENIE_WEBHOOK_TOKEN` as a bearer token in a custom header): each newly created alert starts an analysis of `OPSGENIE_REPO_URL`, with the alert as a log line followed by its description; repeats of the same alert are skipped
- Generic JSON alert webhook (`/api/v1/rca/webhooks/generic`, `GENERIC_WEBHOOK_SECRET` as an HMAC signature or a bearer token) for tools without a webhook of their own, such as Datadog or Grafana: `title` plus optional `description`, `severity`, `service`, `logs`, `repo`, `branch`, `startedAt`, `url` and `id` (repeats with the same `id` are skipped)
- PagerDuty v3 webhook (`/api/v1/rca/webhooks/pagerduty`, signed with `PAGERDUTY_WEBHOOK_SECRET`): each triggered or reopened incident starts an analysis of `PAGERDUTY_REPO_URL`, with the incident as a log line; repeats are skipped, the test ping answers 200, and a rotated secret's second signature is accepted
- `suspectCommits` in each analysis: up to 3 commits from the time window that last changed the error lines or changed the files in the errors, with reasons; also in the prompt, the chat and postmortem drafts
- Evaluation runs are kept (`RCA_EVAL_RESULTS_DIR` keeps them on disk) and compared with the previous run: cases that newly fail or pass and the biggest score drops; `GET /api/v1/rca/eval/runs` and `GET /api/v1/rca/eval/runs/{id}`
- A GitHub Actions run link pasted into the chat is analyzed straight away, without a round trip through the model
- `POST /api/v1/rca/analyze/github-run` analyzes a failed GitHub Actions run from its link, with its failed jobs' logs, and saves it to history
- Slack alert posts name up to two past incidents that read alike, with their root cause and review, and link to the postmortem draft when `RCA_PUBLIC_URL` is set
- Web app "Past analyses" panel: a Trends tab with incidents per day by severity, incidents that keep coming back and files that keep coming up; bundled frontend rebuilt
- `GET /api/v1/rca/analyses/trends`: incidents per day, severity and source over the last `days`, the files that keep coming up, and groups of incidents that keep coming back
- Prometheus Alertmanager webhook (`/api/v1/rca/webhooks/alertmanager`, bearer token `ALERTMANAGER_WEBHOOK_TOKEN`): each firing alert group starts one analysis, with every firing alert as a log line
- Alert webhooks skip repeats: the same workflow failing again on the same commit, or the same Sentry issue, within `RCA_ALERTS_DEDUP_WINDOW` (default 30m) gets `200 duplicate` instead of a second analysis
- Web app "Past analyses" panel: review an analysis (correct, partly correct or wrong, with a note), filter by review, see review accuracy, open similar past incidents and download the postmortem draft; bundled frontend rebuilt
- Postmortem drafts: `GET /api/v1/rca/analyses/{id}/postmortem` renders a saved analysis as Markdown (summary table, root cause, evidence, related commits, code, action-item checklist, review and similar past incidents); `download=true` saves it as `rca-<id>.md`
- Similar past incidents: `GET /api/v1/rca/analyses/{id}/similar` ranks saved analyses by TF-IDF similarity of issue, root cause, evidence, file names and review notes; new analyses get up to 3 similar reviewed past incidents in their prompt (`RCA_PAST_INCIDENTS_IN_PROMPT`, on by default; never in evaluation runs)
- Reviews of saved analyses: `PUT`/`DELETE /api/v1/rca/analyses/{id}/feedback` records whether an analysis was correct, partly correct or wrong, with an optional note; `GET /api/v1/rca/analyses?feedback=` filters by review and `GET /api/v1/rca/analyses/stats` reports accuracy
- Evaluation set: 10 past-incident cases under `src/main/resources/eval/incidents/`, scored by `POST /api/v1/rca/eval/runs` (off unless `RCA_EVAL_ENABLED=true`); extra cases from `RCA_EVAL_DIR`
- Web app "Past analyses" panel: search saved analyses by text and severity and open any one in full
- Alert webhooks: `POST /api/v1/rca/webhooks/github` (failed GitHub Actions runs, with failed job logs when `GITHUB_TOKEN` allows) and `POST /api/v1/rca/webhooks/sentry` (alert rules and new issues, stack trace as log input) start an analysis in the background after an HMAC-SHA256 signature check; results are saved to history and posted to Slack when `SLACK_WEBHOOK_URL` is set
- Analysis history: every analysis from the API and chat is saved (in memory, or as JSON files under `RCA_HISTORY_DIR`), with `GET /api/v1/rca/analyses` (search by text and severity) and `GET /api/v1/rca/analyses/{id}`; analyze responses now carry `analysisId`
- Non-numeric query parameters now return 400 `InvalidParameter` instead of 500
- Root `npm test` and Vitest `*.test.ts` so buyers detect a runnable suite at HEAD
- Offline CI job that unsets LLM/AWS credentials before `make test`
- Maven lock snapshot `dependency-tree.lock` with CI drift check and a failing-on-drift assertion
- Reusable Terraform `modules/rca-service`, encrypted S3 + DynamoDB `backend.tf`, plan/Checkov/tfsec gates
- API 400 coverage in `ValidationTest` for malformed/missing analyze, chat, and fix bodies
- Frontend `npm audit --audit-level=high` after `npm ci`
- OpenAPI spec at `docs/openapi.yaml`; Jakarta `@NotNull` / `@NotEmpty` / `@NotBlank` on API DTOs
- `VITE_API_PROXY` in `.env.example`
- JaCoCo coverage gate raised to 70%

## 1.0.0-SNAPSHOT

Current feature set on `main` (tag `v1.0.0` after verify is green):

- Root cause analysis API (`POST /api/v1/rca/analyze`) with log, git, and code context
- Conversational chat UI and `POST /api/v1/rca/chat`
- Auto-fix PR/MR flow for GitHub and GitLab
- Pluggable LLM providers: OpenRouter, OpenAI, Bedrock, and offline `fake`
- Docker Compose + Dev Container one-command startup
- Actuator health/metrics, JSON logging, JaCoCo 70% gate, OWASP audit in CI
