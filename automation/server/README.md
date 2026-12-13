# Cloud Run + Cloud Tasks GitHub App Webhook Server (`courseauto.webhook`)

Event-driven grading dispatcher for the course. Uses a two-stage GCP Always Free pipeline (`us-central1`, zero cron, strict \$0.00):

1. **Fast ingress (`POST /webhook`)**: verifies `X-Hub-Signature-256`, invalidates the cached `roster.yml` on `push` to `<course_repo>`, and on `workflow_run.completed` immediately enqueues a durable task onto **Cloud Tasks** (`pulse-course-ops`) and returns **`202 Accepted` in < 0.5 s** (well under GitHub's 10 s webhook timeout, even when Claude proof reviews take 20+ s).
2. **Serialized durable worker (`POST /worker`)**: Cloud Tasks dispatches tasks one at a time (`--max-concurrent-dispatches=1`) with a Google-signed **OIDC Bearer JWT** (verified against `CLOUD_RUN_SERVICE_URL` and `CLOUD_RUN_SERVICE_ACCOUNT`), giving Cloud Run full request-based CPU for up to 300 s.
   - **Durable retries**: queue configured with `max-attempts=10`, `min-backoff=5s`, `max-backoff=300s`, `max-doublings=5` (~20 min of automatic exponential-backoff retries across GitHub 5xx/429 outages).
   - **Final-attempt mentor alert**: if retries are exhausted on attempt 10, `/worker` logs a structured `ERROR` and best-effort opens/updates a `course-ops-alert` issue on `<course_repo>` mentioning the mentor.
   - **Manual `course-ops.yml` serialization**: when `GCP_WIF_PROVIDER` + `GCP_TASK_QUEUE` are set, manual **Actions → `course-ops` → Run workflow** (`minutes: 0`) enqueues onto the exact same Cloud Tasks queue via WIF, so manual runs and webhooks never race.

## Architecture
- **Region & scaling**: `us-central1` (Tier 1 + 1 GiB/mo free North America egress), `--min-instances=0`, `--max-instances=1`, `--concurrency=80`, `512Mi`, `1 vCPU`, `300s` timeout.
- **Health endpoints**: `GET /` and `GET /health` return `200 {"ok": true, ...}` (Cloud Run reserves `/healthz`, so do not use it).
- **Image**: `us-central1-docker.pkg.dev/jabcad/course-ops/pulse-course-ops` (built in GitHub Actions with Docker, zero Cloud Build / GCS buckets; Artifact Registry `keep-latest-2` cleanup policy).
- **Secrets** (GCP Secret Manager, mounted into `pulse-course-ops@jabcad.iam.gserviceaccount.com`):
  - `course-app-private-key` — GitHub App PEM private key (`COURSE_APP_ID`, e.g. `6159291`)
  - `course-webhook-secret` — HMAC-SHA256 webhook secret configured on the GitHub App
  - `course-anthropic-api-key` — Claude API key for PR proof / peer-review advice

## Automatic deploys (`deploy-webhook.yml`)

`.github/workflows/deploy-webhook.yml` builds and deploys directly from the checked-out commit (tagging the image with `git rev-parse --short=12 HEAD`) whenever `v1` moves or on manual `workflow_dispatch`, authenticating to GCP via keyless **Workload Identity Federation** (no GCP keys stored in GitHub). Required course-repo Actions variables:
- `GCP_WIF_PROVIDER` — full Workload Identity Provider resource name
- `GCP_DEPLOY_SA` — deployer service account email
- `GCP_PROJECT_ID` — GCP project ID (e.g. `jabcad`)
- `GCP_RUNTIME_SA` — Cloud Run runtime service account email
- `GCP_TASK_QUEUE` — Cloud Tasks queue name (e.g. `pulse-course-ops`)
- `GCP_SERVICE_URL` — Cloud Run base URL (OIDC audience & `/worker` target)
- Optional: `GCP_REGION` (default `us-central1`), `GCP_SERVICE_NAME` (default `pulse-course-ops`), `GCP_AR_REPO` (default `course-ops`)
