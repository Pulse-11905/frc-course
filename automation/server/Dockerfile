# Minimal Cloud Run container for the PULSE 11905 GitHub App webhook server (courseauto.webhook).
# Build context: course/ root (see automation/server/README.md).
FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PYTHONUTF8=1 \
    PYTHONPATH=/app/automation \
    COURSE_ROOT=/app \
    PORT=8080

WORKDIR /app

COPY automation/server/requirements.txt /tmp/requirements.txt
RUN pip install --no-cache-dir -r /tmp/requirements.txt && rm /tmp/requirements.txt

COPY automation/courseauto /app/automation/courseauto
COPY chapters /app/chapters
COPY roster.yml /app/roster.yml

RUN useradd --create-home --uid 10001 appuser && chown -R appuser:appuser /app
USER appuser

EXPOSE 8080
CMD ["python", "-P", "-m", "courseauto.webhook"]
