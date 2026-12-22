#!/usr/bin/env bash
set -euo pipefail

HOST="${EAM_DEPLOY_HOST:-47.76.68.118}"
PORT="${EAM_DEPLOY_PORT:-22}"
DEPLOY_USER="${EAM_DEPLOY_USER:-root}"
SITE="${EAM_SITE_URL:-http://eam.ycoda.cn}"
KEY="${EAM_DEPLOY_KEY:-$HOME/.ssh/eam_deploy}"
REVISION="${EAM_REVISION:-$(git rev-parse HEAD)}"
SHORT="${REVISION:0:7}"
JAR="website/backend/target/eam-backend-0.1.0-SNAPSHOT.jar"
DIST="website/frontend/dist"
REMOTE_ROOT="/www/wwwroot/eam"
RELEASE_DIR="$REMOTE_ROOT/releases/EAM-$SHORT-$(date -u +%Y%m%d%H%M%S)"
HOST_KEY="ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOv0veQYHj1w+LI95gc6bpxgNwuUe2kxX0IANIk0VyPE"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

[ -f "$KEY" ] || { echo "missing deployment key: $KEY" >&2; exit 1; }
[ -f "$JAR" ] || { echo "missing backend artifact: $JAR" >&2; exit 1; }
[ -f "$DIST/index.html" ] || { echo "missing frontend dist: $DIST" >&2; exit 1; }

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
KNOWN_HOSTS="$TMP/known_hosts"
printf '%s %s\n' "$HOST" "$HOST_KEY" > "$KNOWN_HOSTS"

SSH_OPTS=(-i "$KEY" -p "$PORT" -o IdentitiesOnly=yes -o BatchMode=yes -o StrictHostKeyChecking=yes -o UserKnownHostsFile="$KNOWN_HOSTS" -o ConnectTimeout=20 -o ServerAliveInterval=15)
SCP_OPTS=(-i "$KEY" -P "$PORT" -o IdentitiesOnly=yes -o BatchMode=yes -o StrictHostKeyChecking=yes -o UserKnownHostsFile="$KNOWN_HOSTS" -o ConnectTimeout=20)
TARGET="$DEPLOY_USER@$HOST"

JAR_SHA="$(sha256sum "$JAR" | awk '{print $1}')"

echo "[deploy] uploading release $REVISION to $HOST"
ssh "${SSH_OPTS[@]}" "$TARGET" "mkdir -p '$RELEASE_DIR'"
tar -C "$DIST" -czf "$TMP/frontend.tgz" .
scp "${SCP_OPTS[@]}" "$TMP/frontend.tgz" "$TARGET:$RELEASE_DIR/frontend.tgz"
scp "${SCP_OPTS[@]}" "$JAR" "$TARGET:$RELEASE_DIR/eam-backend.jar"

echo "[deploy] activating release on server"
ssh "${SSH_OPTS[@]}" "$TARGET" "bash -s -- '$RELEASE_DIR' '$JAR_SHA' '$REVISION'" < "$SCRIPT_DIR/remote-deploy.sh"

echo "[deploy] verifying public site"
curl -fsS --max-time 30 "${SITE%/}/" -o "$TMP/live-index.html"
sed 's/\r$//' "$TMP/live-index.html" > "$TMP/live-index.norm"
sed 's/\r$//' "$DIST/index.html" > "$TMP/local-index.norm"
cmp "$TMP/live-index.norm" "$TMP/local-index.norm"

for asset in $(grep -oE '/assets/[A-Za-z0-9._-]+' "$DIST/index.html" | sort -u); do
  code="$(curl -sS -o /dev/null -w '%{http_code}' --max-time 20 "${SITE%/}$asset")"
  if [ "$code" != "200" ]; then
    echo "[deploy] asset check failed: $asset -> $code" >&2
    exit 1
  fi
  echo "[deploy] asset $asset -> $code"
done

echo "[deploy] success: $REVISION"
