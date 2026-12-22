#!/usr/bin/env bash
# Nightly database dump, encrypted and sent off the VPS with restic. Reads /opt/bloom/restic.env:
#   RESTIC_REPOSITORY, RESTIC_PASSWORD and the backend credentials (AWS_ACCESS_KEY_ID / AWS_SECRET_ACCESS_KEY
#   for S3-compatible storage, or an sftp: repository for a storage box).
set -euo pipefail
cd "$(dirname "$0")"
set -a; source ./restic.env; set +a

# Dumped to a private file and read back before it is sent: piped straight into restic, a dump that dies halfway
# would still become the latest snapshot, the one a restore takes.
dump="$(mktemp)"
trap 'rm -f "$dump"' EXIT
db=(docker compose -f docker-compose.prod.yml exec -T db)
"${db[@]}" pg_dump -U "${DB_USER:-bloom}" -Fc bloom > "$dump"
"${db[@]}" pg_restore --list < "$dump" > /dev/null

restic backup --stdin --stdin-filename bloom.dump --tag bloom < "$dump"

restic forget --tag bloom --keep-daily 14 --keep-weekly 8 --prune
