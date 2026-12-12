# Cloud Run GitHub App Webhook Server (`courseauto.webhook`)

Event-driven replacement for `course-ops.yml` cron polling. Runs `courseauto.ops` directly inside GCP Cloud Run (Always Free tier, scale-to-zero, `europe-west1`) whenever a student repo's workflow completes (`workflow_run.completed`).

## Architecture
- **Image**: `europe-west1-docker.pkg.dev/jabcad/course-ops/pulse-course-ops:latest` (slim Python 3.12 container with `automation/courseauto`, `chapters/`, `roster.yml`).
- **Live roster**: fetches `roster.yml` from `Pulse-11905/frc-course@main` (60 s TTL, invalidated immediately on `push` to `frc-course`), so adding students requires no redeploy.
- **Secrets** (GCP Secret Manager, mounted into `pulse-course-ops@jabcad.iam.gserviceaccount.com`):
  - `course-app-private-key` — GitHub App PEM private key for `pulse-11905-course` (`6159291`)
  - `course-webhook-secret` — HMAC-SHA256 webhook secret configured on the GitHub App
  - `course-anthropic-api-key` — Claude API key for PR proof / peer-review advice

## Redeploy after changing `courseauto/` or `chapters/`

Run from `course/`:

```powershell
$stage = Join-Path $env:TEMP 'pulse-course-ops-stage'
if (Test-Path $stage) { Remove-Item -Recurse -Force $stage }
New-Item -ItemType Directory -Path "$stage\automation\server" -Force | Out-Null
Copy-Item -Recurse automation\courseauto "$stage\automation\courseauto"
Copy-Item automation\server\Dockerfile, automation\server\requirements.txt "$stage\automation\server\"
Copy-Item -Recurse chapters "$stage\chapters"
Copy-Item roster.yml "$stage\roster.yml"
Copy-Item automation\server\Dockerfile "$stage\Dockerfile"

gcloud builds submit $stage --project jabcad `
  --tag europe-west1-docker.pkg.dev/jabcad/course-ops/pulse-course-ops:latest

gcloud run deploy pulse-course-ops --project jabcad --region europe-west1 `
  --image europe-west1-docker.pkg.dev/jabcad/course-ops/pulse-course-ops:latest
```
