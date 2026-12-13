# Cloud Run GitHub App Webhook Server (`courseauto.webhook`)

Event-driven grading dispatcher for the course. Runs `courseauto.ops` directly on GCP Cloud Run (Always Free tier, scale-to-zero, `us-central1`, `--max-instances=1`) whenever a student repo's workflow completes (`workflow_run.completed`).

## Architecture
- **Region & scaling**: `us-central1` (Tier 1 + 1 GiB/mo free North America egress), `--min-instances=0`, `--max-instances=1`, `--concurrency=80`, `512Mi`, `1 vCPU`, `300s` timeout. A single instance keeps the per-repo lock strictly serialized so back-to-back runs in the same student repo can never double-process an artifact.
- **Health endpoints**: `GET /` and `GET /health` return `200 {"ok": true, ...}` (Cloud Run reserves `/healthz`, so do not use it).
- **Retries**: `POST /webhook` verifies `X-Hub-Signature-256`, mints/caches a scoped installation token for `pulse-11905-course`, fetches live `roster.yml` from `<course_repo>@main` (60 s TTL, invalidated immediately on `push` to `<course_repo>`), and runs `Ops.poll_once(only=repo)` with bounded backoff retries for artifact-listing lag (`2 s, 3 s`) and transient GitHub 5xx/429 errors (`2 s, 4 s, 8 s, 16 s`). If still deferred after retries, it returns HTTP `503` so GitHub's Webhook Deliveries log flags it clearly (and mentors can redeliver or click **Actions → course-ops → Run workflow** for a manual pass).
- **Image**: `us-central1-docker.pkg.dev/jabcad/course-ops/pulse-course-ops` (Artifact Registry with `keep-latest-2` cleanup policy).
- **Secrets** (GCP Secret Manager, mounted into `pulse-course-ops@jabcad.iam.gserviceaccount.com`):
  - `course-app-private-key` — GitHub App PEM private key (`COURSE_APP_ID`, e.g. `6159291`)
  - `course-webhook-secret` — HMAC-SHA256 webhook secret configured on the GitHub App
  - `course-anthropic-api-key` — Claude API key for PR proof / peer-review advice

## Automatic deploys (`deploy-webhook.yml`)

`.github/workflows/deploy-webhook.yml` builds and deploys directly from the pinned `v1` tag whenever `v1` moves (or on manual `workflow_dispatch`), authenticating to GCP via keyless **Workload Identity Federation** (no GCP keys stored in GitHub). Required course-repo Actions variables:
- `GCP_WIF_PROVIDER` — full Workload Identity Provider resource name
- `GCP_DEPLOY_SA` — deployer service account email
- `GCP_PROJECT_ID` — GCP project ID (e.g. `jabcad`)
- `GCP_RUNTIME_SA` — Cloud Run runtime service account email
- Optional: `GCP_REGION` (default `us-central1`), `GCP_SERVICE_NAME` (default `pulse-course-ops`), `GCP_AR_REPO` (default `course-ops`)
