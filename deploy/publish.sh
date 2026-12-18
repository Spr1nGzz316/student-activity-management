#!/bin/bash
# Run only from a reviewed release extracted below /opt/activity/releases/.
# v004/v005/v006 are additive and change only the formal schema. Uploads, legacy DB and TLS are untouched.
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
test -s "$stage/schema.sql"
test -s "$stage/plan-b-migrate.sh"
test -s "$stage/004_activity_demos.sql"
test -s "$stage/005_demo_operation_epoch.sql"
test -s "$stage/006_manual_attendance.sql"
test -s "$stage/verify-manual-attendance.sql"
bash -n "$stage/plan-b-migrate.sh"
if [[ -n "${EXPECTED_BASELINE_JAR:-}" ]]; then
  [[ "$EXPECTED_BASELINE_JAR" =~ ^[0-9a-f]{64}$ ]]
  printf '%s  activity.jar\n' "$EXPECTED_BASELINE_JAR" | sha256sum -c -
fi
if [[ -n "${EXPECTED_BASELINE_INDEX:-}" ]]; then
  [[ "$EXPECTED_BASELINE_INDEX" =~ ^[0-9a-f]{64}$ ]]
  printf '%s  dist/index.html\n' "$EXPECTED_BASELINE_INDEX" | sha256sum -c -
fi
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
cp -p activity.jar compose.yaml bootstrap.sh https.template https.ready schema.sql "$backup/"
cp -p conf/https.conf "$backup/web.conf"
cp -a dist "$backup/dist"
for f in race-runtime.sh race-schema.sql race-grants.sql; do
  if [[ -f "$f" ]]; then cp -p "$f" "$backup/"; fi
done
old_legacy_running=false
if [[ "$(docker inspect --format '{{.State.Running}}' activity-race-demo-api-1 2>/dev/null || true)" == true ]]; then old_legacy_running=true; fi
api_switched=false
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

  for f in activity.jar compose.yaml bootstrap.sh https.template https.ready schema.sql; do replace "$backup/$f" "$f"; done
  for f in race-runtime.sh race-schema.sql race-grants.sql; do
    if [[ -f "$backup/$f" ]]; then replace "$backup/$f" "$f"; fi
  done
  replace "$backup/web.conf" conf/https.conf
  static_files "$backup/dist"
  if [[ "$api_switched" == true ]]; then docker compose up -d --no-deps --force-recreate api; fi
  if [[ "$old_legacy_running" == true ]]; then docker compose --profile legacy-demo up -d --no-deps --force-recreate race-demo-api; fi
  reload_web
  exit 1
}
status() {
  curl --silent --max-time 5 --resolve "$ip:443:127.0.0.1" -o /dev/null -w '%{http_code}' "https://$ip$1"
}
assert_no_live_checkins() {
  local open
  open=$(docker compose exec -T db sh -ec '
    export MYSQL_PWD="$MYSQL_PASSWORD"
    exec mysql -h127.0.0.1 -uactivity_app student_activity_management --batch --skip-column-names "$@"
  ' sh -e 'SELECT COUNT(*) FROM activity a JOIN checkin_setting c ON c.activity_id=a.id
    WHERE a.deleted_at IS NULL AND a.published_at IS NOT NULL AND c.enabled=1 AND c.opens_at<=NOW()
      AND LEAST(c.closes_at,a.end_time)>NOW();')
  if [[ "$open" != 0 ]]; then
    echo 'An active formal check-in is open; refusing to restart the production API.' >&2
    return 1
  fi
  local demo
  demo=$(docker compose exec -T db sh -ec '
    export MYSQL_PWD="$MYSQL_PASSWORD"
    exec mysql -h127.0.0.1 -uactivity_app student_activity_management --batch --skip-column-names "$@"
  ' sh -e "SELECT COUNT(*) FROM activity_demo_round
      WHERE IS_USED_LOCK(CONCAT('activity.demo.v1.',activity_id)) IS NOT NULL;")
  if [[ "$demo" != 0 ]]; then
    echo 'An activity demo operation is in progress; refusing to restart the production API.' >&2
    return 1
  fi
}
assert_no_live_checkins
# Old running code remains untouched if the backup or schema preflight fails.
# Any one additive ALTER that already succeeded is safe to leave for a retry.
bash "$stage/plan-b-migrate.sh" "$backup"
trap rollback ERR
# The previous service and state are never connected to the formal API or copied to its DB.
if [[ "$old_legacy_running" == true ]]; then docker compose --profile legacy-demo stop race-demo-api; fi
replace "$stage/schema.sql" schema.sql
if ! cmp -s "$stage/activity.jar" activity.jar || ! cmp -s "$stage/compose.yaml" compose.yaml; then
  replace "$stage/activity.jar" activity.jar
  replace "$stage/compose.yaml" compose.yaml
  assert_no_live_checkins
  api_switched=true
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
[[ "$(status /api/concurrency-demo)" == 410 ]]
[[ "$(status /api/concurrency-demo/edit)" == 410 ]]
[[ "$(status /api/activity-demos)" == 401 ]]
[[ "$(status /api/concurrency-demo/isolated-check)" == 404 ]]
trap - ERR
docker compose ps
echo "Release verified."
