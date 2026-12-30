#!/usr/bin/env bash
set -euo pipefail

ROOT=/www/wwwroot/eam
RELEASE_DIR="$1"
EXPECT_JAR_SHA="$2"
REVISION="${3:-unknown}"
JAR="$ROOT/backend/eam-backend.jar"
FRONT="$ROOT/frontend"

healthy() {
  local i
  for i in $(seq 1 90); do
    if curl -fsS --max-time 2 http://127.0.0.1:8080/actuator/health 2>/dev/null | grep -q '"status":"UP"'; then
      return 0
    fi
    sleep 1
  done
  return 1
}

echo "[remote] release=$RELEASE_DIR revision=$REVISION"
test -f "$RELEASE_DIR/eam-backend.jar"
test -f "$RELEASE_DIR/frontend.tgz"
echo "$EXPECT_JAR_SHA  $RELEASE_DIR/eam-backend.jar" | sha256sum -c -

mkdir -p "$RELEASE_DIR/frontend"
tar -xzf "$RELEASE_DIR/frontend.tgz" -C "$RELEASE_DIR/frontend"
test -f "$RELEASE_DIR/frontend/index.html"

healthy || { echo "existing backend is not healthy before deploy" >&2; exit 1; }

cp -p "$JAR" "$RELEASE_DIR/eam-backend.before.jar"
cp -p "$FRONT/index.html" "$RELEASE_DIR/index.before.html"

cp "$RELEASE_DIR/eam-backend.jar" "$ROOT/backend/.eam-backend.jar.next"
chmod 644 "$ROOT/backend/.eam-backend.jar.next"
chown root:root "$ROOT/backend/.eam-backend.jar.next"
mv -f "$ROOT/backend/.eam-backend.jar.next" "$JAR"

if systemctl restart eam-backend && healthy; then
  echo "[remote] backend healthy"
else
  echo "[remote] backend failed, rolling back" >&2
  cp -p "$RELEASE_DIR/eam-backend.before.jar" "$ROOT/backend/.eam-backend.jar.restore"
  mv -f "$ROOT/backend/.eam-backend.jar.restore" "$JAR"
  systemctl restart eam-backend || true
  healthy || true
  exit 1
fi

mkdir -p "$FRONT/assets"
cp -a "$RELEASE_DIR/frontend/assets/." "$FRONT/assets/"

for entry in "$RELEASE_DIR/frontend"/*; do
  name="$(basename "$entry")"
  if [ "$name" = "index.html" ] || [ "$name" = "assets" ]; then
    continue
  fi
  next="$FRONT/.$name.next"
  rm -rf -- "$next"
  cp -a "$entry" "$next"
  rm -rf -- "$FRONT/$name"
  mv -f -- "$next" "$FRONT/$name"
done

cp "$RELEASE_DIR/frontend/index.html" "$FRONT/.index.html.next"
chmod 644 "$FRONT/.index.html.next"
mv -f "$FRONT/.index.html.next" "$FRONT/index.html"

printf '%s\n' "$REVISION" > "$RELEASE_DIR/revision.txt"
rm -rf "$RELEASE_DIR/frontend" "$RELEASE_DIR/frontend.tgz" "$RELEASE_DIR/eam-backend.jar"
ls -1dt "$ROOT"/releases/EAM-???????-?????????????? 2>/dev/null | tail -n +11 | xargs -r rm -rf
echo "[remote] deploy complete"
