# RCA Agent

This is a **Java / Spring Boot backend** service. Terraform under [`deploy/terraform`](deploy/terraform/README.md) is **optional AWS deployment tooling only** and is not required to install, test, or run the app.

Root Cause Analysis Agent analyzes logs and git history, then uses a pluggable LLM to identify likely root causes and optional auto-fix pull requests.

## Requirements

- JDK 21+ (see `.tool-versions`)
- Maven 3.9+ (or use the included `./mvnw` wrapper)
- Docker and Docker Compose (optional, for isolated startup)
- Node.js 22+ (optional, for the chat UI)

No live LLM, AWS, or GitHub credentials are required to **build, test, or start** the app. Use `LLM_PROVIDER=fake` (the Docker default) for fully offline runs.

## Testing

The runnable test suite is **JUnit 5** (Maven Surefire, `**/*Test.java` under `src/test/java`) plus a small Vitest file at `frontend/src/formatTime.test.ts`. GitHub Actions runs `mvn test` via `./mvnw -B test` on every push.

```bash
./mvnw -B test         # JUnit 5 (same as: mvn test)
make test              # ./mvnw -B test
./tests/test_rca.sh    # same as make test
npm test               # from repo root: same as ./mvnw -B test
cd frontend && npm test  # vitest run
make verify            # ./mvnw -B clean verify (JaCoCo 70% gate)
```

Frontend (optional UI):

```bash
cd frontend
npm ci                 # lockfile-backed install (package-lock.json)
npm test               # typecheck (same as CI)
```

Maven dependencies are pinned by the committed snapshot `dependency-tree.lock` (CI fails on drift, and also asserts that a mutated lock fails the check). Terraform providers are pinned by `deploy/terraform/.terraform.lock.hcl`. Frontend uses `frontend/package-lock.json`; CI runs `npm ci` then `npm audit --audit-level=high`.

OWASP dependency-check in CI needs a free [NVD API key](https://nvd.nist.gov/developers/request-an-api-key) stored as repository secret `NVD_API_KEY`. Without it the job skips with a warning (Dependabot PRs skip the job entirely).

## Install, build, and test (fresh clone)

```bash
git clone <this-repo-url> RCAAgent
cd RCAAgent
cp .env.example .env   # optional; not needed for tests

# Run the JUnit 5 test suite (no API keys)
make test
# Full suite + coverage report + 70% coverage gate
make verify
```

Expected result: Maven exits `0`. Coverage HTML is written to `target/site/jacoco/index.html`.

Other useful commands:

| Command | What it does |
|---------|----------------|
| `./mvnw test` | Unit and integration tests only |
| `./mvnw clean verify` | Tests + JaCoCo report + **70% coverage check** |
| `./mvnw fmt:check` | Google Java Format check (fails on unformatted files) |
| `./mvnw fmt:format` | Apply Google Java Format |
| `./mvnw checkstyle:check` | Checkstyle lint |
| `./mvnw spring-boot:run -Dspring-boot.run.profiles=offline` | Run API locally with the fake LLM |

CI runs `make test`, `./mvnw fmt:check`, and `./mvnw clean verify` on every push and pull request.

## One-command Docker startup

From a clean clone (no API keys required):

```bash
docker compose up --build
```

This starts:

- **rca-agent** on [http://localhost:8080](http://localhost:8080) with `LLM_PROVIDER=fake`
- **frontend** on [http://localhost:3000](http://localhost:3000), proxied to the API

Health checks:

- App: `GET http://localhost:8080/api/v1/rca/health`
- Actuator: `GET http://localhost:8080/actuator/health`

To use a real provider, copy `.env.example` to `.env`, set keys, and set `LLM_PROVIDER=openrouter` (or `openai` / `bedrock`) in that file — or export it — then `docker compose up`. Compose still activates the `offline` profile by default; that profile now honors `LLM_PROVIDER` (default `fake`) instead of forcing the fake bean.

## Configuration

See [`.env.example`](.env.example) for every environment variable. Common values:

| Variable | Purpose | Default |
|----------|---------|---------|
| `LLM_PROVIDER` | `fake`, `openrouter`, `openai`, or `bedrock` | `openrouter` without a profile; `fake` when `offline` is active unless `LLM_PROVIDER` is set |
| `OPENROUTER_API_KEY` | OpenRouter key | empty |
| `RCA_PROMPT_MAX_CHARS` | Largest analysis prompt sent to the LLM, in characters; longer logs, code and git history are shortened to fit (`0` = no limit) | `100000` |
| `OPENAI_API_KEY` | OpenAI key | empty |
| `AWS_REGION` | Bedrock region | `us-east-1` |
| `RCA_ANALYSIS_CACHE_TTL` | The same analysis request sent again within this time gets the earlier answer, with no new LLM call (`0` turns it off) | `10m` |
| `GITHUB_TOKEN` | Optional; needed only for auto-fix PRs | empty |
| `RCA_REDACT_SECRETS` | Mask API keys, tokens, passwords, private keys and URL credentials in logs, the issue description and chat messages before they are sent to the LLM | `true` |
| `RCA_HISTORY_ENABLED` | Save each analysis so it can be listed and reopened | `true` |
| `RCA_HISTORY_DIR` | Directory for saved analyses (one JSON file each); blank keeps them in memory only | empty |
| `RCA_HISTORY_MAX_ENTRIES` | Oldest analyses are dropped past this count | `500` |
| `RCA_HISTORY_MAX_AGE` | Analyses older than this are deleted, such as `90d` (`0` keeps them until the count limit) | `0` |
| `RCA_HISTORY_DELETE_TOKEN` | Turns on `DELETE /api/v1/rca/analyses/{id}`; callers send it as `Authorization: Bearer <token>` | empty (off) |
| `RCA_PAST_INCIDENTS_IN_PROMPT` | Add reviewed past analyses that look like a new issue to its prompt | `true` |
| `GITHUB_WEBHOOK_SECRET` | Turns on the GitHub Actions webhook; must match the secret set on the GitHub webhook | empty (off) |
| `SENTRY_WEBHOOK_SECRET` | Turns on the Sentry webhook; the Sentry integration's client secret | empty (off) |
| `CIRCLECI_WEBHOOK_SECRET` | Turns on the CircleCI webhook; the secret set on the CircleCI project's webhook | empty (off) |
| `CIRCLECI_REPO_URL` | Repository to analyze for every CircleCI workflow, such as a mirror | the pipeline's repository |
| `ALERTMANAGER_WEBHOOK_TOKEN` | Turns on the Prometheus Alertmanager webhook; the bearer token Alertmanager sends | empty (off) |
| `ALERTMANAGER_REPO_URL` / `ALERTMANAGER_REPO_BRANCH` | Repository and branch to analyze for Alertmanager alerts | `GIT_REPO_URL`, default branch |
| `PAGERDUTY_WEBHOOK_SECRET` | Turns on the PagerDuty webhook; the secret PagerDuty shows when you add the webhook subscription | empty (off) |
| `PAGERDUTY_REPO_URL` / `PAGERDUTY_REPO_BRANCH` | Repository and branch to analyze for PagerDuty incidents | `GIT_REPO_URL`, default branch |
| `GITLAB_WEBHOOK_TOKEN` | Turns on the GitLab pipeline webhook; the secret token set on the GitLab webhook | empty (off) |
| `GITLAB_REPO_URL` | Repository to analyze for every GitLab pipeline, such as a mirror | the pipeline's project |
| `GENERIC_WEBHOOK_SECRET` | Turns on the generic JSON alert webhook; senders sign the body with it or send it as a bearer token | empty (off) |
| `GENERIC_REPO_URL` / `GENERIC_REPO_BRANCH` | Repository and branch to analyze when a generic alert names none | `GIT_REPO_URL`, default branch |
| `OPSGENIE_WEBHOOK_TOKEN` | Turns on the Opsgenie webhook; the bearer token you add to the Opsgenie webhook integration as a custom header | empty (off) |
| `OPSGENIE_REPO_URL` / `OPSGENIE_REPO_BRANCH` | Repository and branch to analyze for Opsgenie alerts | `GIT_REPO_URL`, default branch |
| `JENKINS_WEBHOOK_TOKEN` | Turns on the Jenkins webhook; Jenkins sends it as `?token=` on the endpoint's URL | empty (off) |
| `JENKINS_REPO_URL` | Repository to analyze for every Jenkins build, instead of the build's own | the build's https repository, else `GIT_REPO_URL` |
| `RCA_ALERTS_DEDUP_WINDOW` | How long a repeat of the same alert is skipped after it starts an analysis (`0` turns this off) | `30m` |
| `SENTRY_REPO_URL` / `SENTRY_REPO_BRANCH` | Repository and branch to analyze for Sentry alerts | `GIT_REPO_URL`, default branch |
| `SLACK_WEBHOOK_URL` | Slack incoming webhook (https) that receives each alert's result | empty (off) |
| `RCA_PUBLIC_URL` | Where people reach this service (https), such as `https://rca.example.com`; Slack posts then link to each analysis's postmortem draft | empty |
| `SLACK_DIGEST_CRON` | When to post the weekly incident digest to Slack and Teams, as a Spring cron expression such as `0 0 9 * * MON` | empty (off) |
| `SLACK_DIGEST_ZONE` | Time zone of the digest's schedule and of the days it counts, such as `Asia/Kolkata` | `UTC` |
| `TEAMS_WEBHOOK_URL` | Microsoft Teams webhook (https) that receives each alert's result, from a Teams Workflows "Post to a channel when a webhook request is received" flow or an older incoming webhook | empty (off) |
| `RCA_EVAL_ENABLED` | Turn on the evaluation API (each case is a real LLM call) | `false` |
| `RCA_EVAL_DIR` | Directory with extra evaluation cases (`*.json`) | empty |
| `RCA_EVAL_PASS_THRESHOLD` | Score a case needs to pass (0 to 1) | `0.7` |
| `RCA_EVAL_RESULTS_DIR` | Directory that keeps evaluation runs across restarts | empty (memory only) |
| `RCA_RATE_LIMIT_PER_MINUTE` | Requests each client may make per minute to analyze, chat, auto-fix and GitHub run analysis, the requests that call the LLM; more get `429` | `0` (no limit) |
| `RCA_RATE_LIMIT_TRUST_FORWARDED_FOR` | Count clients by the last `X-Forwarded-For` address, for a service behind one load balancer | `false` |
| `VITE_API_PROXY` | Vite dev-server proxy target for the API | `http://localhost:8080` |

## API

Machine-readable schema: [docs/openapi.yaml](docs/openapi.yaml). Request bodies are validated with Jakarta Bean Validation (`@Valid`, `@NotNull`, `@NotBlank`) on the controllers.

| Method | Path | Description |
|--------|------|-------------|
| `POST` | `/api/v1/rca/analyze` | Root cause analysis (`issueDescription` required) |
| `GET` | `/api/v1/rca/analyses` | Saved analyses, newest first (`q`, `severity`, `feedback`, `source`, `repo`, `commit`, `limit`) |
| `GET` | `/api/v1/rca/analyses/stats` | How many analyses were reviewed and how many were right |
| `GET` | `/api/v1/rca/analyses/export` | Saved analyses as a CSV file (`q`, `severity`, `feedback`, `source`, `repo`, `commit`, `days`, `limit` up to 10000, default 1000) |
| `GET` | `/api/v1/rca/analyses/digest` | The weekly incident digest posted to Slack, as text (`days`, default 7; `tz`) |
| `GET` | `/api/v1/rca/analyses/trends` | Incidents per day, severity and source, files that keep coming up, and incidents that keep coming back (`days`, default 14; `tz`, default UTC) |
| `GET` | `/api/v1/rca/analyses/{id}` | One saved analysis in full |
| `DELETE` | `/api/v1/rca/analyses/{id}` | Delete a saved analysis (and its file); needs `Authorization: Bearer <RCA_HISTORY_DELETE_TOKEN>`, off while that is unset |
| `GET` | `/api/v1/rca/analyses/{id}/similar` | Saved analyses that read like this one (`limit`, default 5) |
| `GET` | `/api/v1/rca/analyses/{id}/postmortem` | A Markdown postmortem draft (`download=true` to save it as a file) |
| `POST` | `/api/v1/rca/analyses/{id}/postmortem/issue` | Open the postmortem draft as a GitHub issue (optional `repo`, `X-GitHub-Token` header) |
| `PUT` | `/api/v1/rca/analyses/{id}/feedback` | Review an analysis (`verdict`: `CORRECT`, `PARTIAL` or `WRONG`, optional `note`) |
| `DELETE` | `/api/v1/rca/analyses/{id}/feedback` | Remove an analysis's review |
| `POST` | `/api/v1/rca/webhooks/github` | GitHub `workflow_run` webhook; failed runs start an analysis |
| `POST` | `/api/v1/rca/webhooks/sentry` | Sentry alert-rule and new-issue webhook |
| `POST` | `/api/v1/rca/webhooks/circleci` | CircleCI webhook; failed workflows start an analysis |
| `POST` | `/api/v1/rca/webhooks/alertmanager` | Prometheus Alertmanager webhook; firing alert groups start an analysis |
| `POST` | `/api/v1/rca/webhooks/pagerduty` | PagerDuty v3 webhook; triggered and reopened incidents start an analysis |
| `POST` | `/api/v1/rca/webhooks/gitlab` | GitLab pipeline webhook; failed pipelines start an analysis |
| `POST` | `/api/v1/rca/webhooks/opsgenie` | Opsgenie webhook integration; newly created alerts start an analysis |
| `POST` | `/api/v1/rca/webhooks/generic` | A plain JSON alert from any tool (Datadog, Grafana, a script); starts an analysis |
| `POST` | `/api/v1/rca/webhooks/jenkins` | Jenkins Notification plugin; failed and unstable builds start an analysis |
| `GET` | `/api/v1/rca/eval/cases` | Evaluation cases (needs `RCA_EVAL_ENABLED=true`) |
| `GET` | `/api/v1/rca/eval/runs` | Earlier evaluation runs, newest first, and what got worse in each |
| `POST` | `/api/v1/rca/eval/runs` | Run the evaluation set and score each answer (optional `caseIds`) |
| `POST` | `/api/v1/rca/chat` | Conversational RCA |
| `POST` | `/api/v1/rca/fix` | Generate a fix PR (`X-GitHub-Token` header) |
| `GET` | `/api/v1/rca/health` | Liveness string |
| `GET` | `/api/v1/rca/status` | Setup check: LLM provider and model and whether its key is set, history storage, which alert webhooks and notification targets are on, alert queue use, and plain-language `problems` (such as a missing API key or a history directory that can't be written) and `warnings`; `ready` is `false` while there are problems. No secrets, URLs or paths |
| `GET` | `/actuator/health` | Spring Actuator health |
| `GET` | `/actuator/prometheus` | Metrics, including every LLM call: `rca_llm_requests_total` (by `provider`, `outcome` and `error` class), `rca_llm_duration_seconds`, prompt and answer sizes (`rca_llm_prompt_chars`, `rca_llm_response_chars`) and calls waiting now (`rca_llm_in_flight`) |

Minimal analyze request (works with the fake provider):

```bash
curl -s http://localhost:8080/api/v1/rca/analyze \
  -H 'Content-Type: application/json' \
  -d '{"issueDescription":"NullPointerException on login","logContent":"ERROR NPE at UserService.java:42"}'
```

### Prompt size

A huge log paste or a long git history can make a prompt bigger than the model accepts, and costs more on every call. Analysis prompts are kept under `RCA_PROMPT_MAX_CHARS` characters (default `100000`, about 25,000 tokens): when a prompt would be longer, its longest sections (log summary, code context, git history, past incidents) are shortened, each to the same size, while shorter sections and the issue description stay whole. A shortened section keeps its start and its end, cut at line ends, with a note such as `[... 58535 characters left out to fit the prompt size limit ...]` where the middle was, so the first errors and the last ones both reach the model. The service log names what was cut. Raise the limit for models with a bigger context window, or set `0` to send everything.

### Suspect commits

When an analysis has a repository and its logs point at files and lines (a stack trace, `file:line`), the response's `suspectCommits` lists up to 3 commits from the time window that most likely caused it: first those that last changed the lines around an error line (from `git blame`, 3 lines either side), then those that changed a file the errors point at. Each comes with its reasons, such as `last changed the lines around UserService.java:42`. They are also given to the model as suspects to check against the evidence, shown as the likely culprit in the chat, listed with their reasons under **Suspect changes** in the chat's result card and in **Past analyses**, and listed in the postmortem draft. A file named only by its name, as in a Java stack trace, is looked up in the repository first, so blame works for it too.

### Repeat requests

Sending the same analysis again soon after, such as a double click, a client retry or a teammate pasting the same logs, doesn't pay for a second LLM call: within `RCA_ANALYSIS_CACHE_TTL` (default `10m`) a request with the same issue description, log content, repository, branch and time window gets the earlier answer, with the same `analysisId` and `analyzedAt`, and no second analysis is saved. A request that arrives while the same one is still running waits for it and shares its answer. Requests that read `logFilePath` from disk are never cached, a failed analysis is not kept, and an answer whose saved analysis was deleted since is analyzed again. Up to `RCA_ANALYSIS_CACHE_MAX_ENTRIES` (default `100`) answers are kept in memory, as hashes of the requests. New commits pushed to the repository within the window are not seen until it ends, so set `RCA_ANALYSIS_CACHE_TTL=0` to always analyze afresh. Hits, misses and shared answers are counted in the `rca_analysis_cache_total` metric at `/actuator/prometheus`.

### Analyze a GitHub Actions run

Paste the link to a failed run and get its analysis, without setting up the webhook. The run's failed jobs' logs, repository, branch and the commits from the day before it are used, as for a webhook delivery, and the result is saved to history. Public repositories work without a token; private ones, and job logs, need `GITHUB_TOKEN` with read access to Actions. Links to a job in the run work too, and a link to an attempt analyzes that attempt rather than the latest. When GitHub rate-limits the service, the answer says so (502) instead of reporting the run as missing. For GitHub Enterprise, set `GITHUB_API_URL` and use links to that server.

```bash
curl -s -X POST http://localhost:8080/api/v1/rca/analyze/github-run \
  -H 'Content-Type: application/json' \
  -d '{"runUrl":"https://github.com/acme/shop/actions/runs/123456789"}'
```

A run that is still going or that didn't fail answers `409`, and one GitHub doesn't show answers `404`.

In the web app's chat, paste the run's link into a message and it is analyzed straight away, with the usual result card. You can then ask for a fix pull request as for any other analysis.

### Log formats

`logContent` can be JSON lines, CloudWatch output or plain text. In plain text, a line that starts with a timestamp starts a new entry, in the layouts of Logback, Log4j, Spring Boot, Python `logging` and similar: a space or `T` between date and time, a dot or comma before the fraction, `Z`, an offset or no zone (read as UTC), and the level right after the timestamp or after a thread or logger name. A line that starts with a level and no timestamp, such as Maven's `[ERROR] ...`, gets that level.

Some layouts are read by their own shape, also when they are mixed with other lines:

- **syslog**, as in `/var/log/syslog`, `journalctl` and rsyslog forwarding: RFC 3164 (`<11>Dec 22 10:30:00 web1 checkout[42]: payment failed`, with or without the `<priority>`) and RFC 5424. The level comes from the priority, or else from a level word in the message; dates without a year are read as this year in UTC.
- **klog**, as Kubernetes components and many Go services write it (`E1222 10:30:01.123456 1 controller.go:123] sync failed`): `I`, `W`, `E` and `F` give the level, and the file stays in the message so its code can be looked up.
- **logfmt**, as Go's `slog`, logrus, go-kit and Heroku write it (`time=... level=error msg="db timeout" err="context deadline exceeded" caller=db.go:42`): the other pairs follow the message, and `\n` in a quoted value is read as a new line, so a stack trace in it is kept.
- **Kubernetes node logs** (`/var/log/containers/*.log`): the `stdout F` / `stderr F` after the runtime's timestamp is taken off and the logged line is read as usual, stack traces included.
- **JSON**: Docker's `json-file` records (`{"log": "...", "stream": "stderr", "time": "..."}`) are read through the logged line, and trace lines that Docker splits into records of their own are put back with their error; pino and bunyan's numeric levels (`50` is error); epoch times in seconds to nanoseconds (zap's `ts`, pino's `time`); `journalctl -o json` (`MESSAGE`, `PRIORITY`); Google Cloud's `textPayload`, structlog's `event` and Elastic Common Schema's `log.level`; and level names such as `err`, `crit` or `dpanic`.

Stack traces stay with the line that logged them, so the model sees an error together with its exception and frames, and the time window isn't stretched by trace lines that have no timestamp. Java traces (`at ...`, `Caused by:`, `... 12 more`) and Python tracebacks are recognized, also when every line carries a timestamp, as in GitHub Actions logs; a trace with no log line before it becomes an error entry of its own. In the prompt, long runs of frames are shortened to the first 8 and last 4 of each exception, and every `Caused by:` is kept. In JSON logs, a stack trace in `stack_trace`, `stackTrace`, `exc_info`, `exception`, `error.stack_trace` or `err.stack` is added to the message.

### Secrets in logs

Before log lines, the issue description and chat messages go to the LLM provider, secrets in them are masked as `[REDACTED:<kind>]`, so the model still sees that a value was there: AWS access key ids, GitHub, Slack, OpenAI, Anthropic, Stripe and Google API keys, JWTs, `Bearer`/`Basic` credentials, PEM private keys, the user and password in URLs (`postgres://app:pw@db` becomes `postgres://[REDACTED:url-credentials]@db`), and values after keys such as `password`, `secret`, `token`, `api_key` or `X-Api-Key` (`password=hunter2`, `"api_key": "..."`). Values that hide nothing (`null`, `${DB_SECRET}`, `****`, a plain lowercase word as in `token: expired`) and names like `max_tokens` or `PasswordPolicy.java:31` are left alone. In the chat, a message is masked before it is kept in the conversation, so a log pasted with a password in it never reaches the model, on that turn or later ones (a GitHub token pasted for auto-fix is still taken out and kept for the fix, as before). Source code and git history in the prompt are not masked. Set `RCA_REDACT_SECRETS=false` to send logs and messages as they are.

### Analysis history

Every analysis from `/analyze` and from chat is saved, and the response carries its `analysisId`. Raw log content is not stored, and secrets in what is stored (the issue description, repository, root cause, evidence, recommendations and review notes) are masked before saving, as `[REDACTED:<kind>]`, with the same rules as the text sent to the LLM (see [Secrets in logs](#secrets-in-logs)); the analyze response itself is returned as it is. With `RCA_REDACT_SECRETS=false`, only GitHub tokens and credentials in URLs are masked. Analyses saved before this masking keep what they had. Set `RCA_HISTORY_DIR` to keep history across restarts.

```bash
curl -s 'http://localhost:8080/api/v1/rca/analyses?q=login&severity=HIGH&limit=10'
curl -s http://localhost:8080/api/v1/rca/analyses/<analysisId>
```

Narrow the list down by what started an analysis (`source`, such as `sentry`, `chat` or `github-actions`), by repository (`repo`, any part of its path or URL, such as `acme/shop`), or by commit (`commit`, a hash or its first 4 or more hex digits). The commit filter finds every analysis that named that commit as a suspect or related commit, so after a bad deploy you can see all the incidents a change was blamed for. The CSV export takes the same filters.

```bash
curl -s 'http://localhost:8080/api/v1/rca/analyses?commit=1a2b3c4d'
curl -s 'http://localhost:8080/api/v1/rca/analyses?source=pagerduty&repo=acme/shop'
```

To keep history from growing forever, set `RCA_HISTORY_MAX_AGE` (for example `90d` or `720h`): analyses older than that are deleted on startup, when a new one is saved, and once an hour, files included. `RCA_HISTORY_MAX_ENTRIES` still applies on top. To delete one analysis now, for example one whose issue description holds something that shouldn't be kept, set `RCA_HISTORY_DELETE_TOKEN` to a long random value and send it as a bearer token:

```bash
curl -s -X DELETE -H "Authorization: Bearer $RCA_HISTORY_DELETE_TOKEN" \
  http://localhost:8080/api/v1/rca/analyses/<analysisId>
```

It answers `204`, or `404` for an unknown id. Without the token set on the server, deleting is off (`403`); a missing or wrong token gets `401`, checked before the id so callers can't probe which ids exist.

### Reviewing analyses

In the web app, open **Past analyses** and pick an analysis: you can mark it correct, partly correct or wrong with a note, download its postmortem draft, and open similar past incidents. The list shows each analysis's review, filters by review, and shows how many analyses were reviewed and how often they were right. The **Trends** tab charts incidents per day by severity over the last 7, 14, 30 or 90 days (in your browser's time zone), lists incidents that keep coming back and files that keep coming up, and opens the newest analysis behind each.

Mark whether an analysis found the real root cause, so you can see how often the agent is right and find the ones it got wrong. A review is a verdict (`CORRECT`, `PARTIAL` or `WRONG`) and an optional note of up to 2000 characters, such as what the cause turned out to be. A new review replaces the old one, and it is saved with the analysis (on disk too when `RCA_HISTORY_DIR` is set).

```bash
curl -s -X PUT http://localhost:8080/api/v1/rca/analyses/<analysisId>/feedback \
  -H 'Content-Type: application/json' \
  -d '{"verdict":"WRONG","note":"It was the Redis eviction policy, not the deploy"}'
curl -s 'http://localhost:8080/api/v1/rca/analyses?feedback=wrong'     # or correct, partial, reviewed, none
curl -s http://localhost:8080/api/v1/rca/analyses/stats
# {"total":42,"reviewed":10,"correct":6,"partial":2,"wrong":2,"accuracy":0.7}
```

`accuracy` counts a partly correct analysis as half right, and is `null` until something is reviewed. Wrong analyses with a note are good candidates for new evaluation cases.

To take analyses into a spreadsheet or an incident review, export them as CSV, newest first, with the same filters as the list (`source`, `repo` and `commit` too) plus `days` (only analyses saved in the last that many days):

```bash
curl -s -OJ 'http://localhost:8080/api/v1/rca/analyses/export?days=30&severity=HIGH'
# saves rca-analyses-<today>.csv
```

Columns: `id`, `created_at`, `source`, `severity`, `issue`, `root_cause`, `repo`, `branch`, `recommendations` (one per line), `suspect_commits` (short hashes), `review`, `review_note`, `reviewed_at` and `postmortem_issues` (issue links). A field that a spreadsheet would read as a formula, such as an alert title starting with `=`, gets a leading `'`.

### Similar past incidents

`GET /api/v1/rca/analyses/{id}/similar` lists saved analyses that read like this one, most similar first, each with a `score` from 0 to 1. It compares the issue description, root cause, log evidence, file names and review notes, weighting words by how rare they are across your history (TF-IDF cosine similarity), so `HikariPool` timeouts match other pool exhaustion incidents and not every incident that mentions `src/main/java`. Matches under 0.1 are left out.

```bash
curl -s 'http://localhost:8080/api/v1/rca/analyses/<analysisId>/similar?limit=3'
# [{"id":"…","issueDescription":"Orders API times out at peak traffic","severity":"HIGH","feedback":"CORRECT","score":0.41}, …]
```

In the chat, when a finished analysis reads like a saved past incident (a score of at least 0.3), its suggested replies get a **🕘 Seen before?** button. Pressing it, or typing "seen before?" or "have we seen this before?", lists up to 3 such incidents with their date, the root cause found then, how they were reviewed and their analysis id, straight from the history, without asking the model. The button shows in the current web app as it is, since suggested replies come from the server.

New analyses learn from reviewed ones. When an analysis from `/analyze`, chat or an alert webhook starts, up to 3 reviewed past analyses that score at least 0.2 against its issue description and log summary are added to the prompt, with the root cause each one gave, its verdict and the reviewer's note. The model is told to treat them as hints and check them against the evidence. Unreviewed analyses are never added, evaluation runs never use them, and `RCA_PAST_INCIDENTS_IN_PROMPT=false` turns this off. A custom prompt set with `RCA_PROMPT_PATH` gets them through a `{{pastIncidents}}` placeholder.

### Postmortem drafts

`GET /api/v1/rca/analyses/{id}/postmortem` turns a saved analysis into a Markdown postmortem you can paste into a doc, wiki or ticket: a summary table (severity, time, source, repository, review), what happened, the root cause, the log evidence, suspect and related commits, the code at the error locations, the recommendations as an action-item checklist, the review note and up to 3 similar past incidents. Issue text, root causes, recommendations and notes are escaped, so Markdown inside them shows as plain text and can't add headings, links or action items of its own. Add `download=true` to get it as `rca-<id>.md`. It is a draft: read it before you share it.

```bash
curl -s -OJ 'http://localhost:8080/api/v1/rca/analyses/<analysisId>/postmortem?download=true'
```

To track the action items where the team already works, open the draft as a GitHub issue. It is titled `Postmortem: <issue>` and the analysis keeps it (in `postmortemIssues`, one per repository), so asking again for the same repository returns the same issue instead of opening a second one. The issue goes to the analysis's repository unless you name another with `repo` (`owner/name` or a URL). With your own token in `X-GitHub-Token` it can go to any repository that token can write to; without one, the service's `GITHUB_TOKEN` is used, and then only for the analysis's repository or `GIT_REPO_URL`, so the API can't be used to open issues wherever that token reaches. The answer is `201` with the issue's `number` and `url`, or `200` with the earlier issue; GitHub's refusals (a bad token, no access, issues turned off) come back as `502` with the reason.

```bash
curl -s -X POST http://localhost:8080/api/v1/rca/analyses/<analysisId>/postmortem/issue \
  -H "X-GitHub-Token: $MY_GITHUB_TOKEN" \
  -H 'Content-Type: application/json' -d '{"repo":"acme/shop"}'
# {"repo":"acme/shop","number":128,"url":"https://github.com/acme/shop/issues/128","createdAt":"…"}
```

`GET /api/v1/rca/analyses/trends` adds up the last `days` days (1 to 90, default 14, today included), counted in the time zone `tz` (default UTC):

- `total`, `bySeverity` (most severe first) and `bySource` (`api`, `chat`, a webhook name)
- `perDay`: one entry per day, oldest first, with zeros for quiet days, ready to chart
- `hotFiles`: files that two or more analyses pointed at, in a code snippet or a related commit, with how many and which; up to 10
- `recurring`: groups of two or more analyses that read alike (the same TF-IDF comparison as similar incidents, at a similarity of 0.35 or more), so you can see a problem coming back; up to 5

```bash
curl -s 'http://localhost:8080/api/v1/rca/analyses/trends?days=30&tz=Asia/Kolkata'
```

### Alert webhooks

Alerts can start an analysis on their own. Each webhook stays off until its secret is set, checks the HMAC-SHA256 signature (for Alertmanager and Opsgenie, the bearer token; for GitLab, the `X-Gitlab-Token` header; for generic alerts, either) on every delivery, and answers `202` once the analysis is queued (`503` if too many are already queued, so the sender retries). The result is saved to history and, when `SLACK_WEBHOOK_URL` is set, posted to Slack with the severity, root cause, first recommendation and a link back to the alert. The post also names up to two past incidents that read like it (similarity 0.3 or more), with their root cause and how they were reviewed, so the team sees a problem coming back, and links to the postmortem draft when `RCA_PUBLIC_URL` is set.

- **GitHub Actions:** add a repository or organization webhook pointing at `/api/v1/rca/webhooks/github`, content type `application/json`, with the "Workflow runs" event and your `GITHUB_WEBHOOK_SECRET`. Failed or timed-out runs are analyzed against the run's repository and branch, looking at commits from the 24 hours before the run. When `GITHUB_TOKEN` can read Actions, the tail of each failed job's log (`GITHUB_WEBHOOK_MAX_LOG_LINES`, default 300) is included.
- **Sentry:** create an internal integration with the webhook URL `/api/v1/rca/webhooks/sentry`, turn on "Alert Rule Action" and the issue webhook, and set `SENTRY_WEBHOOK_SECRET` to its client secret. Add the integration as an action on an alert rule. The event's stack trace becomes the log input, so the analysis can open the failing lines in `SENTRY_REPO_URL`.
- **CircleCI:** in the project's settings, under Webhooks, add a webhook pointing at `/api/v1/rca/webhooks/circleci` with the event "Workflow Completed" and a secret, and set `CIRCLECI_WEBHOOK_SECRET` to that secret. Each delivery is checked against its `circleci-signature` header. A workflow that ends `failed` or `error` starts an analysis of the pipeline's own repository (for a pull request from a fork, the fork) and branch, with the commits from the day before the workflow started; set `CIRCLECI_REPO_URL` to analyze another repository, such as a mirror, and `GIT_REPO_URL` is used when the pipeline names no https repository. Job logs are not fetched yet, so the analysis works from the failure, the commit and the code. Rerunning the failed jobs of the same commit is a repeat and is skipped; passing, canceled and on-hold workflows and other events are answered `200` and ignored.
- **Prometheus Alertmanager:** add a webhook receiver pointing at `/api/v1/rca/webhooks/alertmanager`, with `http_config.authorization.credentials` set to your `ALERTMANAGER_WEBHOOK_TOKEN` (Alertmanager sends it as a bearer token). Each firing alert group becomes one analysis of `ALERTMANAGER_REPO_URL`: every firing alert is a log line with its labels and summary, and commits from the 24 hours before the first alert started are checked. Resolved groups are ignored.

```yaml
receivers:
  - name: rca-agent
    webhook_configs:
      - url: https://rca.example.com/api/v1/rca/webhooks/alertmanager
        http_config:
          authorization:
            credentials: <ALERTMANAGER_WEBHOOK_TOKEN>
```

- **PagerDuty:** in PagerDuty, add a generic webhook (v3) subscription for a service or account pointing at `/api/v1/rca/webhooks/pagerduty`, with the event types "incident.triggered" and "incident.reopened", and set `PAGERDUTY_WEBHOOK_SECRET` to the secret PagerDuty shows once it is created. Each triggered or reopened incident becomes one analysis of `PAGERDUTY_REPO_URL`: the incident is a log line with its number, priority, service and urgency, and commits from the 24 hours before it started are checked. Signatures are checked against every `v1=` value in `X-PagerDuty-Signature`, so rotating the secret doesn't drop deliveries, and PagerDuty's test ping answers `200`. Other events, such as acknowledged or resolved, are ignored.

- **GitLab CI:** in the GitLab project (or group), add a webhook under Settings > Webhooks pointing at `/api/v1/rca/webhooks/gitlab`, with the trigger "Pipeline events" and a secret token, and set `GITLAB_WEBHOOK_TOKEN` to that token. Each failed pipeline becomes one analysis of the pipeline's project (its https clone URL; `GITLAB_REPO_URL` overrides it, and `GIT_REPO_URL` is used when the project has no https URL) on the pipeline's branch: the pipeline is a log line with its project, ref, commit and commit title, followed by one line per failed job with its stage, GitLab's failure reason (such as `script_failure` or `stuck_or_timeout_failure`) and runner; jobs allowed to fail are warnings. Commits from the 24 hours before the pipeline started are checked, and the alert links back to the pipeline. Job logs are not fetched. Pipelines that pass, are running or were canceled, and other events, are ignored.

- **Opsgenie:** in Opsgenie, add a Webhook integration with the URL `/api/v1/rca/webhooks/opsgenie`, turn on "Alert is created" under the actions it forwards, and add the custom header `Authorization` with the value `Bearer <OPSGENIE_WEBHOOK_TOKEN>`. Each newly created alert becomes one analysis of `OPSGENIE_REPO_URL`: the alert is a log line with its short id, priority, entity, source and tags, followed by the lines of its description (up to 200), which often hold the error itself, and commits from the 24 hours before it was created are checked. P4 and P5 alerts are logged as warnings. Other actions, such as acknowledge, close or a note, are ignored.

- **Jenkins:** install the Notification plugin and, in the job's "Job Notifications", add an endpoint with format JSON, protocol HTTP, the URL `https://rca.example.com/api/v1/rca/webhooks/jenkins?token=<JENKINS_WEBHOOK_TOKEN>`, and "Log" set to the number of console lines to send (such as 300; `0` sends none). A build that ends FAILURE or UNSTABLE becomes one analysis of the build's own https repository and branch (or `JENKINS_REPO_URL`, else `GIT_REPO_URL`): the build is a log line with the job, number, branch and commit, followed by the console lines (the last 500 at most), and commits from the 24 hours before the build started are checked. The plugin sends both a COMPLETED and a FINALIZED notice, so the second is skipped as a repeat, as is the same job failing again on the same commit (a rebuild); without a commit, only copies of the same build repeat. Successful, aborted and not-built builds are ignored. A proxy or script can send the token as `Authorization: Bearer <token>` or `X-Jenkins-Token` instead.

- **Any other tool (generic JSON):** set `GENERIC_WEBHOOK_SECRET` and have the tool post JSON to `/api/v1/rca/webhooks/generic`, either signed (`X-RCA-Signature: sha256=<hex HMAC-SHA256 of the body>`, as GitHub signs) or with `Authorization: Bearer <GENERIC_WEBHOOK_SECRET>` for tools that can only set headers, such as Datadog or Grafana webhooks. Only `title` is required (`400` without it). `logs` (a string or an array of lines, up to 500) become the log input, or else the alert itself becomes one log line; `repo` and `branch` pick what to analyze (else `GENERIC_REPO_URL`); `startedAt` (ISO-8601) sets the 24-hour commit window; `url` links back to the alert; and `id` marks repeats.

```bash
body='{"id":"dd-123","title":"Checkout p99 above 2s","severity":"critical","service":"checkout-api",
       "startedAt":"2026-12-13T10:00:00Z","logs":["2026-12-13T09:59:58Z ERROR HikariPool-1 - Connection is not available"]}'
curl -s -X POST https://rca.example.com/api/v1/rca/webhooks/generic \
  -H 'Content-Type: application/json' \
  -H "X-RCA-Signature: sha256=$(printf '%s' "$body" | openssl dgst -sha256 -hmac "$GENERIC_WEBHOOK_SECRET" -r | cut -d' ' -f1)" \
  -d "$body"
```

Repeats are skipped: when the same alert started an analysis within `RCA_ALERTS_DEDUP_WINDOW` (default 30 minutes), the webhook answers `200` with `"status": "duplicate"` and nothing is analyzed. A GitHub alert repeats when the same workflow fails again on the same commit, such as a re-run; a new commit is a new alert. A Sentry alert repeats when it is for the same Sentry issue, whether it came from an alert rule or the issue webhook; one without an issue id is always analyzed. An Alertmanager group repeats when Alertmanager resends it with the same firing alerts. A PagerDuty incident repeats when PagerDuty delivers the same event for it again; reopening it is a new alert. An Opsgenie alert repeats when Opsgenie delivers its creation again. A GitLab pipeline repeats when it is retried, or when another pipeline fails for the same commit from the same trigger (such as a push); a new commit is a new alert. A generic alert repeats when it has the same `id`; one without an `id` is always analyzed. An analysis that fails doesn't count, so the next copy is tried again.

`rca.alerts.received` (tags `source`, `outcome`) counts deliveries in `/actuator/prometheus`.

### Microsoft Teams

To get alert results in a Teams channel, create a webhook for it and set `TEAMS_WEBHOOK_URL`: in Teams, open the channel's Workflows and pick "Post to a channel when a webhook request is received" (or use an older incoming webhook connector), then copy the URL it shows. Each result is posted as an Adaptive Card with the issue, severity, root cause, first step and up to two past incidents that read like it, with buttons to open the alert and, when `RCA_PUBLIC_URL` is set, the postmortem draft; an analysis that fails is posted with its reason. Teams works alongside Slack or on its own. Alert text can't add links of its own to the card. The weekly digest is posted to Teams too (see below).

### Weekly Slack and Teams digest

Set `SLACK_DIGEST_CRON` (with `SLACK_WEBHOOK_URL`, `TEAMS_WEBHOOK_URL` or both) and the service posts a digest of the last 7 days' incidents to Slack and to Teams, as an Adaptive Card, on that schedule: how many were analyzed by severity and by source, up to five incidents that keep coming back (with how often and when last), and up to five files that keep coming up. With `RCA_PUBLIC_URL` set, each recurring incident links to its latest postmortem draft. The schedule is a Spring cron expression (seconds first) in `SLACK_DIGEST_ZONE`, which also decides where each day starts; an invalid expression stops startup with a message naming the setting.

```bash
SLACK_DIGEST_CRON='0 0 9 * * MON' SLACK_DIGEST_ZONE=Asia/Kolkata   # Mondays 9 AM IST
curl -s 'http://localhost:8080/api/v1/rca/analyses/digest?days=7'  # preview it
curl -s 'http://localhost:8080/api/v1/rca/analyses/digest?format=teams'  # the Teams card, as JSON
```

### Evaluation set

`src/main/resources/eval/incidents/` holds 10 past-incident cases (connection pool exhaustion, an NPE after deploy, heap OOM, a downstream timeout, a missing secret, a full disk, a DB deadlock, an expired TLS certificate, API rate limiting, and a cache format change). Each has an issue description, logs, and what a correct analysis should say. Run them against your configured LLM to see how well it finds root causes, and to compare providers, models or prompt changes.

```bash
RCA_EVAL_ENABLED=true ./mvnw spring-boot:run
curl -s http://localhost:8080/api/v1/rca/eval/cases
curl -s -X POST http://localhost:8080/api/v1/rca/eval/runs                       # all cases
curl -s -X POST http://localhost:8080/api/v1/rca/eval/runs \
  -H 'Content-Type: application/json' -d '{"caseIds":["db-pool-exhausted"]}'    # some cases
```

Each case scores 0 to 1: half for the share of expected keywords found in the root cause or evidence (an entry like `"pool|hikari"` matches either word), 0.3 for a matching severity, and 0.2 for giving at least `minRecommendations` recommendations. A case passes at `RCA_EVAL_PASS_THRESHOLD`. Runs are not saved to the analysis history. Only one run happens at a time; a second request while one is running gets `409 EvalRunning`. The eval API has no authentication of its own, so turn it on only where untrusted clients can't reach it. Add your own incidents as JSON files in `RCA_EVAL_DIR` with the same shape (see below).

Each run gets an `id` and is kept, the latest 50 in memory and every one on disk when `RCA_EVAL_RESULTS_DIR` is set. `GET /eval/runs` lists the latest 50, and `GET /eval/runs/{id}` also finds older runs on disk. A new run is compared with the previous run of the same provider, over the cases both ran: its `comparison` gives how many passed before and now, the average score before and now, the cases that newly fail or newly pass, and up to 5 cases whose score fell by 0.1 or more. So after a prompt or model change you see straight away which incidents it got worse at.

```bash
curl -s 'http://localhost:8080/api/v1/rca/eval/runs?limit=5'
# [{"id":"…","provider":"openai","total":10,"passed":8,"averageScore":0.81,"newlyFailing":["tls-expired"]}, …]
curl -s http://localhost:8080/api/v1/rca/eval/runs/<id>      # the whole report, with its comparison
```

A case file looks like this:

```json
{
  "id": "my-incident",
  "title": "Short name",
  "issueDescription": "What was reported",
  "logContent": "2026-11-03T19:02:41Z ERROR ...",
  "expected": { "severities": ["HIGH"], "rootCauseKeywords": ["pool|hikari"], "minRecommendations": 1 }
}
```

### Rate limiting

Each analysis and chat message is an LLM call, so one client or a script stuck in a loop can run up the provider bill and keep everyone else waiting. Set `RCA_RATE_LIMIT_PER_MINUTE` to cap how many of these requests each client makes per minute: `POST /api/v1/rca/analyze`, `/analyze/github-run`, `/chat` and `/fix` count together. A client may use its whole allowance at once and gets it back evenly over the minute. Past it the service answers `429 Too Many Requests` with a `Retry-After` header (seconds) and `{"code":"RateLimited"}`; every counted request carries `X-RateLimit-Limit` and `X-RateLimit-Remaining`. Other requests, such as history and alert webhooks, are not counted (repeats of the same alert are already skipped).

Clients are told apart by their connection's address. Behind one load balancer, such as the AWS deployment's ALB, every request would come from the balancer, so set `RCA_RATE_LIMIT_TRUST_FORWARDED_FOR=true` to use the last address in `X-Forwarded-For`, the one the balancer adds; leave it off when clients reach the service directly, since they could then send any address. `rca.ratelimit.rejected` (tag `path`) counts refusals in `/actuator/prometheus`.

## Project layout

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for package layering (`controller`, `service`, `analyzer`, `llm`, `fix`).

```
src/main/java/com/rca/agent/   Java API (the product)
src/test/java/                 JUnit 5 + MockMvc tests (no live network)
frontend/                      React + Vite UI
deploy/terraform/              Optional AWS deploy (not required for tests)
```

See [deploy/terraform/README.md](deploy/terraform/README.md) for optional AWS deploy (`terraform fmt` / `validate` / `plan`, Checkov, and tfsec run in CI).

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) and [CHANGELOG.md](CHANGELOG.md). Please keep Java formatted (`./mvnw fmt:format`) and tests green (`make test` / `./mvnw clean verify`).

## License

Released under the [MIT License](LICENSE).
