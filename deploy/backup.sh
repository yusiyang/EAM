#!/usr/bin/env bash
set -euo pipefail
umask 077

if [[ $# -ne 1 || ! -d $1 ]]; then
  printf 'Usage: %s BACKUP_PARENT_DIRECTORY\n' "$0" >&2
  exit 2
fi

script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
backup_parent=$(cd -- "$1" && pwd)
compose=(docker compose --env-file "$script_dir/.env" -f "$script_dir/compose.yml")
staging=$(mktemp -d "$backup_parent/.eam-backup-stage.XXXXXXXX")
trap 'rm -rf -- "$staging"' EXIT

"${compose[@]}" exec -T database pg_dump --format=custom --username=eam eam > "$staging/database.dump"
"${compose[@]}" exec -T backend tar -czf - -C /data attachments > "$staging/attachments.tar.gz"
(
  cd -- "$staging"
  sha256sum database.dump attachments.tar.gz > SHA256SUMS
  sha256sum --check SHA256SUMS
)
backup_name="eam-backup-$(date -u +%Y%m%dT%H%M%S)-${staging##*.}"
mv -T -- "$staging" "$backup_parent/$backup_name"
trap - EXIT
printf 'Backup available at %s\n' "$backup_parent/$backup_name"
