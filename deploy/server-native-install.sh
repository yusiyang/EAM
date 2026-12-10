#!/bin/bash
set -u
APP=${EAM_APP_DIR:-/www/wwwroot/eam}
LOG=$APP/install.log
exec >>"$LOG" 2>&1
echo "=== EAM native install $(date -u) ==="
exec 9>"$APP/.install.lock"
flock -n 9 || { echo "another install running"; exit 0; }
if [ -f "$APP/.install.done" ]; then echo "already installed"; exit 0; fi
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
mkdir -p "$APP/frontend" "$APP/backend" "$APP/attachments" /etc/eam
chown www:www "$APP/attachments" 2>/dev/null || true
chcon -R -t httpd_sys_rw_content_t "$APP/attachments" 2>/dev/null || true

echo "-- java"
if ! command -v java >/dev/null 2>&1; then
  dnf -y install java-17-openjdk-headless || dnf -y install java-21-openjdk-headless || dnf -y install java-latest-openjdk-headless || true
fi
java -version 2>&1 | head -2
MAJOR=$(java -version 2>&1 | sed -n 's/.*version "\([0-9]*\).*/\1/p' | head -1)
if [ "${MAJOR:-0}" -lt 17 ]; then echo "ABORT: Java 17+ is required"; exit 1; fi

echo "-- postgresql"
if ! command -v psql >/dev/null 2>&1; then
  dnf -y module enable postgresql:13 || true
  dnf -y install postgresql-server postgresql || dnf -y install postgresql-server || true
fi
if [ ! -f /var/lib/pgsql/data/PG_VERSION ]; then postgresql-setup --initdb || true; fi
systemctl enable --now postgresql || true
sleep 2
systemctl is-active postgresql || true
HBA=/var/lib/pgsql/data/pg_hba.conf
if [ -f "$HBA" ]; then
  cp -n "$HBA" "$HBA.eam.bak"
  sed -i 's/^\(host[[:space:]]\+all[[:space:]]\+all[[:space:]]\+127\.0\.0\.1\/32[[:space:]]\+\).*/\1md5/' "$HBA"
  sed -i 's/^\(host[[:space:]]\+all[[:space:]]\+all[[:space:]]\+::1\/128[[:space:]]\+\).*/\1md5/' "$HBA"
  systemctl reload postgresql || true
fi

if [ ! -f /etc/eam/eam.env ]; then
  DBP=$(head -c 512 /dev/urandom | tr -dc 'A-Za-z0-9' | head -c 32)
  ADMINP=$(head -c 512 /dev/urandom | tr -dc 'A-Za-z0-9' | head -c 24)
  umask 077
  {
    echo "SPRING_DATASOURCE_URL=jdbc:postgresql://127.0.0.1:5432/eam"
    echo "SPRING_DATASOURCE_USERNAME=eam"
    echo "SPRING_DATASOURCE_PASSWORD=$DBP"
    echo "EAM_ADMIN_PASSWORD=$ADMINP"
    echo "EAM_DEMO_ENABLED=false"
    echo "EAM_ATTACHMENT_DIR=/www/wwwroot/eam/attachments"
    echo "PORT=8080"
    echo "SERVER_ADDRESS=127.0.0.1"
  } > /etc/eam/eam.env
  chmod 600 /etc/eam/eam.env
fi
set -a; . /etc/eam/eam.env; set +a
DBPW="$SPRING_DATASOURCE_PASSWORD"
sudo -u postgres psql -c "ALTER SYSTEM SET password_encryption = 'md5'" >/dev/null 2>&1 || true
sudo -u postgres psql -c "SELECT pg_reload_conf()" >/dev/null 2>&1 || true
sudo -u postgres psql -tAc "SELECT 1 FROM pg_roles WHERE rolname='eam'" | grep -q 1 || sudo -u postgres psql -c "CREATE ROLE eam LOGIN PASSWORD '$DBPW'"
sudo -u postgres psql -tAc "SELECT 1 FROM pg_database WHERE datname='eam'" | grep -q 1 || sudo -u postgres createdb -O eam eam

echo "-- frontend"
tar -xzf "$APP/eam-frontend-dist.tar.gz" -C "$APP/frontend" --strip-components=1
chown -R www:www "$APP/frontend" "$APP/attachments" "$APP/backend" 2>/dev/null || true

echo "-- backend service"
cat >/etc/systemd/system/eam-backend.service <<'UNIT'
[Unit]
Description=EAM architecture asset management backend
After=network.target postgresql.service
[Service]
User=www
Group=www
EnvironmentFile=/etc/eam/eam.env
ExecStart=/usr/bin/java -Xms96m -Xmx512m -jar /www/wwwroot/eam/backend/eam-backend.jar
Restart=always
RestartSec=5
SuccessExitStatus=143
[Install]
WantedBy=multi-user.target
UNIT
systemctl daemon-reload
systemctl enable eam-backend || true
systemctl restart eam-backend

if command -v getenforce >/dev/null 2>&1 && [ "$(getenforce 2>/dev/null)" != "Disabled" ]; then
  setsebool -P httpd_can_network_connect 1 2>/dev/null || true
fi

echo "-- nginx"
cat >/www/server/panel/vhost/nginx/eam.conf <<'CONF'
server {
    listen 18080;
    server_name _;
    root /www/wwwroot/eam/frontend;
    index index.html;
    client_max_body_size 6m;
    add_header X-Content-Type-Options nosniff always;
    add_header Referrer-Policy same-origin always;
    add_header X-Frame-Options DENY always;
    location /api/ {
        proxy_pass http://127.0.0.1:8080;
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_read_timeout 60s;
    }
    location = /actuator/health {
        allow 127.0.0.1;
        deny all;
        proxy_pass http://127.0.0.1:8080/actuator/health;
    }
    location / { try_files $uri $uri/ /index.html; }
}
CONF
/www/server/nginx/sbin/nginx -t
/www/server/nginx/sbin/nginx -s reload || true

echo "-- firewall"
if command -v firewall-cmd >/dev/null 2>&1 && firewall-cmd --state >/dev/null 2>&1; then
  firewall-cmd --permanent --add-port=18080/tcp || true
  firewall-cmd --reload || true
fi

echo "-- verify"
code=000
for i in $(seq 1 90); do
  code=$(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8080/actuator/health || true)
  [ "$code" = "200" ] && break
  sleep 2
done
echo "health=$code"
python3 - <<'PYVERIFY'
import json,os,urllib.request
base='http://127.0.0.1:8080/api/v1'
pw=os.environ.get('EAM_ADMIN_PASSWORD','')
def post(path,body):
    data=json.dumps(body).encode()
    req=urllib.request.Request(base+path,data=data,headers={'Content-Type':'application/json'},method='POST')
    try:
        with urllib.request.urlopen(req,timeout=10) as r: return r.status,json.loads(r.read())
    except Exception as e: return getattr(e,'code',0),str(e)
status,login=post('/session/login',{'username':'admin','password':pw})
print('login_status=',status,'has_token=',isinstance(login,dict) and bool(login.get('token')))
if isinstance(login,dict) and login.get('token'):
    req=urllib.request.Request(base+'/workbench/overview',headers={'Authorization':'Bearer '+login['token']})
    with urllib.request.urlopen(req,timeout=10) as r:
        data=json.loads(r.read()); print('overview_status=',r.status,'assetCount=',data.get('assetCount'))
PYVERIFY
echo "frontend_status=$(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:18080/)"
echo "listen_check:"; ss -lntp 2>/dev/null | grep -E ':(8080|18080|5432)' || true
touch "$APP/.install.done"
echo "=== finished $(date -u) ==="
