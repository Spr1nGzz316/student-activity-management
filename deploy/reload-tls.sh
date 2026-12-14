#!/bin/bash
set -euo pipefail
cd /opt/activity
src="${RENEWED_LINEAGE:?cert path required}"
openssl x509 -in "$src/fullchain.pem" -noout -checkend 3600
install -m 600 "$src/privkey.pem" tls/privkey.pem
install -m 644 "$src/fullchain.pem" tls/fullchain.pem
install -m 644 https.ready conf/https.conf
docker compose exec -T web nginx -t
docker compose exec -T web nginx -s reload
