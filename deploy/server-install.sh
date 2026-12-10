#!/usr/bin/env bash
set -euo pipefail
umask 077

script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
cd -- "$script_dir/.."

if ! command -v docker >/dev/null 2>&1; then
  printf 'Docker Engine is required. Install Docker from the Baota software store or the official repository.\n' >&2
  exit 1
fi
if ! docker compose version >/dev/null 2>&1; then
  printf 'Docker Compose v2 is required (docker compose plugin).\n' >&2
  exit 1
fi

if [[ ! -f deploy/.env ]]; then
  umask 077
  {
    printf 'EAM_DB_PASSWORD=%s\n' "$(openssl rand -base64 36 | tr -d '/+=' | head -c 48)"
    printf 'EAM_ADMIN_PASSWORD=%s\n' "$(openssl rand -base64 36 | tr -d '/+=' | head -c 28)"
    printf 'EAM_WEB_PORT=%s\n' "${EAM_WEB_PORT:-18080}"
    printf 'EAM_DEMO_ENABLED=false\n'
    printf 'EAM_DEMO_PASSWORD=\n'
  } > deploy/.env
  printf 'Created deploy/.env with generated secrets. Store the administrator password securely.\n'
fi

docker compose --env-file deploy/.env -f deploy/compose.yml up -d --build --wait
docker compose --env-file deploy/.env -f deploy/compose.yml ps
printf '\nEAM is bound to 127.0.0.1:%s. Proxy an HTTPS Baota site to it using deploy/baota-site.nginx.conf.\n' \
  "$(grep -E '^EAM_WEB_PORT=' deploy/.env | cut -d= -f2- || printf '18080')"
printf 'Read deploy/.env with the deploying account only and never commit it.\n'
