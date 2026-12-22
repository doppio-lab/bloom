#!/usr/bin/env bash
# Backs up the database, pulls an image and restarts the stack. Usage, from /opt/bloom: ./deploy.sh <tag>
# (tag = commit sha on main). SKIP_BACKUP=1 deploys without the backup, for a first install or a broken repository.
set -euo pipefail
cd "$(dirname "$0")"

# A new version may run migrations when it starts, and those cannot be undone
if [[ -z "${SKIP_BACKUP:-}" && -n "$(docker compose -f docker-compose.prod.yml ps -q db 2>/dev/null)" ]]; then
  ./backup.sh || { echo "Backup failed, nothing was deployed (SKIP_BACKUP=1 to go on without it)" >&2; exit 1; }
fi
previous="$(grep '^BLOOM_TAG=' .env | cut -d= -f2 || true)"

tag="${1:-}"
if [[ -n "$tag" ]]; then
  # Keep the tag in .env so a plain "docker compose up" later restarts the same version
  sed -i.bak "s/^BLOOM_TAG=.*/BLOOM_TAG=${tag}/" .env && rm -f .env.bak
fi

compose=(docker compose -f docker-compose.prod.yml)
"${compose[@]}" pull
"${compose[@]}" up -d --remove-orphans

echo "Waiting for /health..."
for _ in $(seq 1 60); do
  if curl -fsS http://127.0.0.1:8080/health >/dev/null 2>&1; then
    echo "Bloom is up ($(grep '^BLOOM_TAG=' .env | cut -d= -f2))"
    exit 0
  fi
  sleep 2
done
echo "Bloom did not answer within 2 minutes (previous version: ${previous:-none}):" >&2
"${compose[@]}" logs --tail 50 app >&2
exit 1
