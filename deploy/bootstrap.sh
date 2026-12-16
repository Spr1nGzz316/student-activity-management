#!/bin/bash
set -euo pipefail
cd /opt/activity
ip="${1:?public IPv4 required}"
[[ $ip =~ ^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$ ]]
mkdir -p conf acme/.well-known/acme-challenge tls
chmod 700 tls
install -d -m 700 -o 10001 -g 10001 uploads
install -d -m 750 -o root -g 10001 map-pilot
install -d -m 700 -o 10001 -g 10001 map-pilot-usage
chmod 755 dist dist/assets
chmod 644 dist/*.* dist/assets/* activity.jar schema.sql grants.sql
if [[ ! -s .env ]]; then
  if docker volume inspect activity_mysql-data >/dev/null 2>&1; then
    echo 'Existing DB volume found without matching .env, aborting.' >&2
    exit 1
  fi
  (
    umask 077
    echo "ROOT_PASSWORD=$(openssl rand -hex 24)" >.env
    echo "DB_PASSWORD=$(openssl rand -hex 24)" >>.env
    echo "ADMIN_INITIAL=$(openssl rand -hex 12)" >>.env
  )
fi
sed "s/__IP__/$ip/g" http.template > conf/http.conf
sed "s/__IP__/$ip/g" https.template > https.ready
docker compose config --quiet
docker compose up -d web
docker compose up -d db api
docker compose ps
