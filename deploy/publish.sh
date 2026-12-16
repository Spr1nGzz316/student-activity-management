#!/bin/bash
# Run only from a reviewed release extracted below /opt/activity/releases/.
# No SQL, user uploads, credentials or TLS keys are changed by a code release.
set -Eeuo pipefail
umask 077
ip=${1:?public IPv4 required}
[[ $ip =~ ^[0-9]+(\.[0-9]+){3}$ ]]
stage=$(cd "$(dirname "$0")" && pwd -P)
[[ "$stage" =~ ^/opt/activity/releases/[0-9a-f]+$ ]]
cd /opt/activity
exec 9> .release.lock
flock -n 9 || { echo "A deployment is in progress"; exit 1; }
test -s .env
test -s "$stage/activity.jar"
test -s "$stage/dist/index.html"
test -s "$stage/dist/checkin-map-frame.html"
test -s "$stage/dist/checkin-map-frame.js"
test -s "$stage/compose.yaml"
test -s "$stage/https.template"
test -s "$stage/bootstrap.sh"
test ! -L uploads
test ! -L dist
test -d dist/assets
test -s conf/https.conf
test -s https.ready
openssl x509 -in tls/fullchain.pem -checkend 300 -noout
docker compose -f "$stage/compose.yaml" --project-directory /opt/activity config --quiet
mkdir -p "$stage/check"
sed "s/__IP__/$ip/g" "$stage/https.template" > "$stage/check/https.conf"
cp conf/http.conf "$stage/check/http.conf"
docker run --rm --network none --entrypoint nginx \
  -v "$stage/check:/etc/nginx/conf.d:ro" -v "$PWD/tls:/etc/nginx/tls:ro" nginx:stable-alpine -t
install -d -m 700 -o 10001 -g 10001 uploads
test ! -L map-pilot
test ! -L map-pilot-usage
install -d -m 750 -o root -g 10001 map-pilot
install -d -m 700 -o 10001 -g 10001 map-pilot-usage
backup="backups/$(date -u +%Y%m%dT%H%M%S)-$(basename "$stage")"
mkdir -p "$backup"
cp -p activity.jar compose.yaml bootstrap.sh https.template https.ready "$backup/"
cp -p conf/https.conf "$backup/web.conf"
cp -a dist "$backup/dist"
echo "Saved previous release in $backup"
replace() {
  install -m 644 "$1" "$2.pending"
  mv -f "$2.pending" "$2"
}
static_files() {
  # Static assets have content hashes. Publish them before switching index.html.
  install -m 644 "$1"/assets/* dist/assets/
  replace "$1/campus.svg" dist/campus.svg
  local f
  for f in checkin-map-frame.js checkin-map-frame.html; do
    if [[ -f "$1/$f" ]]; then replace "$1/$f" "dist/$f"; else rm -f -- "dist/$f"; fi
  done
  replace "$1/index.html" dist/index.html
}
reload_web() {
  docker compose exec -T web nginx -t
  docker compose exec -T web nginx -s reload
}
rollback() {
  trap - ERR
  set +e
  echo "Release failed. Restoring previous version." >&2
  for f in activity.jar compose.yaml bootstrap.sh https.template https.ready; do replace "$backup/$f" "$f"; done
  replace "$backup/web.conf" conf/https.conf
  static_files "$backup/dist"
  docker compose up -d --no-deps --force-recreate api
  reload_web
  exit 1
}
status() {
  curl --silent --max-time 5 --resolve "$ip:443:127.0.0.1" -o /dev/null -w '%{http_code}' "https://$ip$1"
}
trap rollback ERR
if ! cmp -s "$stage/activity.jar" activity.jar || ! cmp -s "$stage/compose.yaml" compose.yaml; then
  replace "$stage/activity.jar" activity.jar
  replace "$stage/compose.yaml" compose.yaml
  docker compose up -d --no-deps --force-recreate api
fi
for attempt in {1..60}; do
  if [[ "$(status /api/auth/csrf)" == 200 && "$(status /api/activities)" == 401 ]]; then break; fi
  sleep 2
done
[[ "$(status /api/auth/csrf)" == 200 ]]
[[ "$(status /api/activities)" == 401 ]]
[[ "$(status /api/public/activities/invalid)" == 404 ]]
replace "$stage/bootstrap.sh" bootstrap.sh
replace "$stage/https.template" https.template
replace "$stage/check/https.conf" https.ready
if ! cmp -s https.ready conf/https.conf; then
  replace https.ready conf/https.conf
  reload_web
fi
static_files "$stage/dist"
curl -fsS --max-time 8 --resolve "$ip:443:127.0.0.1" "https://$ip/" | cmp - "$stage/dist/index.html"
[[ "$(status /events/preview)" == 200 ]]
headers() { curl -fsS --max-time 8 --resolve "$ip:443:127.0.0.1" -D - -o /dev/null "https://$ip$1"; }
main_headers="$(headers "/?source=release-check")"
public_headers="$(headers "/events/preview")"
grep -Fiq "frame-src https://$ip/checkin-map-frame.html;" <<< "$main_headers"
if grep -Fiq "unsafe-eval" <<< "$main_headers"; then echo "Unexpected main-page script policy" >&2; false; fi
grep -Fiq "frame-src 'none';" <<< "$public_headers"
[[ "$(status /admin/map-pilot)" == 401 ]]
[[ "$(status /checkin-map-frame.html)" == 401 ]]
[[ "$(status /__checkin-map/config)" == 401 ]]
[[ "$(status /_AMapService/v3/place/text)" == 401 ]]
trap - ERR
docker compose ps
echo "Release verified."
