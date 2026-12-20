#!/bin/bash
# v007 release. Run in a verified /opt/activity/releases/<sha-prefix> bundle.
set -Eeuo pipefail
umask 077
ip=$1
[[ $ip =~ ^[0-9]+(\.[0-9]+){3}$ ]]
stage=$(cd "$(dirname "$0")" && pwd -P)
[[ "$stage" =~ ^/opt/activity/releases/[0-9a-f]{16}$ ]]
cd /opt/activity
exec 9>.release.lock
flock -n 9
db=student_activity_management
backup="backups/$(date -u +%Y%m%dT%H%M%S)-$(basename "$stage")"
clone=activity-v007-verify-$(basename "$stage")
api_stopped=false
maintenance=false
db_touched=false
verified=false
clone_started=false
commit=false
for f in activity.jar compose.yaml schema.sql grants.sql bootstrap.sh https.template https.ready conf/https.conf conf/http.conf .env dist/index.html; do test -s "$f"; done
for f in activity.jar compose.yaml schema.sql grants.sql bootstrap.sh https.template verify-v007.sql 007_retire_activity_demos.sql dist/index.html; do test -s "$stage/$f"; done
test -d uploads
test ! -L uploads
test ! -L dist
test -z "$(find uploads -type l -print -quit)"
for pair in EXPECTED_BASELINE_JAR:activity.jar EXPECTED_BASELINE_INDEX:dist/index.html; do
  name=${pair%:*}; path=${pair#*:}; sha=${!name}
  [[ $sha =~ ^[0-9a-f]{64}$ ]]
  printf '%s  %s\n' "$sha" "$path" | sha256sum -c -
done
openssl x509 -in tls/fullchain.pem -checkend 300 -noout
docker compose -f "$stage/compose.yaml" --project-directory /opt/activity config --quiet
mysql_root() {
  docker compose exec -T db sh -ec '
    export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"
    exec "$@"
  ' sh "$@"
}
sql() { mysql_root mysql -uroot --batch --skip-column-names "$db" "$@"; }
clone_sql() { docker exec -i "$clone" mysql -uroot --batch --skip-column-names "$db" "$@"; }
dump_args=(--default-character-set=utf8mb4 --single-transaction --skip-lock-tables
  --no-tablespaces --set-gtid-purged=OFF --hex-blob --add-drop-database
  --order-by-primary --skip-comments --skip-dump-date --databases "$db")
status() { curl --silent --max-time 6 --resolve "$ip:443:127.0.0.1" -o /dev/null -w '%{http_code}' "https://$ip$1"; }
replace() { install -m 644 "$1" "$2.pending"; mv -T "$2.pending" "$2"; }
reload() { docker compose exec -T web nginx -t; docker compose exec -T web nginx -s reload; }
local_api() { docker compose exec -T web wget -T 3 -q -O /dev/null "http://api:8085/api/auth/csrf"; }
await_api() { for i in {1..45}; do if local_api; then return 0; fi; sleep 1; done; return 1; }
static() {
  install -m 644 "$1"/assets/* dist/assets/
  for f in campus.svg checkin-map-frame.html checkin-map-frame.js index.html; do replace "$1/$f" "dist/$f"; done
}
remove_clone() {
  if [[ $clone_started == true ]]; then
    docker rm -fv "$clone" >/dev/null
    clone_started=false
  fi
}
rollback() {
  rc=$?
  trap - EXIT
  set +e
  remove_clone
  if (( rc == 0 )) || [[ $commit == true ]]; then exit "$rc"; fi
  if [[ $maintenance == true || $api_stopped == true ]]; then
    set -e
    if [[ $db_touched == true ]]; then
      [[ $verified == true ]] || exit 98
      docker compose stop api >/dev/null
      (cd "$backup"; sha256sum -c business.sql.gz.sha256 >/dev/null)
      gzip -cd "$backup/business.sql.gz" | mysql_root mysql -uroot --batch
      mysql_root mysqldump -uroot "${dump_args[@]}" | sha256sum | cmp - "$backup/business.raw.sha256"
    fi
    for f in activity.jar compose.yaml schema.sql grants.sql bootstrap.sh https.template https.ready; do replace "$backup/$f" "$f"; done
    static "$backup/dist"
    if [[ $api_stopped == true ]]; then
      docker compose up -d --no-deps --force-recreate api
      await_api
    fi
    replace "$backup/https.conf" conf/https.conf
    reload
    echo "Previous application and compatible database restored." >&2
  fi
  exit "$rc"
}
trap rollback EXIT
# Old application must not restart against a post-migration DB; abort on an active session.
assert_idle() {
  [[ $(sql -e "SELECT COUNT(*) FROM activity a JOIN checkin_setting c ON c.activity_id=a.id
   WHERE a.deleted_at IS NULL AND a.published_at IS NOT NULL AND c.enabled=1
   AND c.opens_at<=NOW() AND LEAST(c.closes_at,a.end_time)>NOW()") == 0 ]]
  if [[ $(sql -e "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='activity_demo_round'") == 1 ]]; then
    [[ $(sql -e "SELECT COUNT(*) FROM activity_demo_round WHERE IS_USED_LOCK(CONCAT('activity.demo.v1.',activity_id)) IS NOT NULL") == 0 ]]
  fi
}
assert_idle
sed "s/__IP__/$ip/g" "$stage/https.template" > "$stage/https.checked"
# Validate candidate nginx before pausing writes.
mkdir -m 700 -p "$stage/nginx-check"
cp "$stage/https.checked" "$stage/nginx-check/https.conf"
cp conf/http.conf "$stage/nginx-check/http.conf"
web_image=$(docker inspect -f '{{.Image}}' "$(docker compose ps -q web)")
db_image=$(docker inspect -f '{{.Image}}' "$(docker compose ps -q db)")
docker run --rm --network none --entrypoint nginx \
  -v "$stage/nginx-check:/etc/nginx/conf.d:ro" -v "$PWD/tls:/etc/nginx/tls:ro" "$web_image" -t
# Local verification server: no ports, no external network, temporary volume only.
docker run -d --name "$clone" --network none -e MYSQL_ALLOW_EMPTY_PASSWORD=1 \
  --memory 640m "$db_image" --skip-log-bin --performance-schema=OFF --innodb-buffer-pool-size=64M >/dev/null
clone_started=true
for i in {1..60}; do
  if docker exec "$clone" mysql -uroot -h127.0.0.1 -e 'SELECT 1' >/dev/null 2>&1; then break; fi
  sleep 1
done
docker exec "$clone" mysql -uroot -h127.0.0.1 -e 'SELECT 1' >/dev/null
mkdir -m 700 "$backup"
cp -p activity.jar compose.yaml schema.sql grants.sql bootstrap.sh https.template https.ready .env "$backup/"
cp -p conf/{http,https}.conf "$backup/"
cp -a dist "$backup/dist"
# Only this site's HTTPS is gated. Stop/drain the API before dumping.
awk '{print} /^[[:space:]]*listen 443 ssl default_server;/ {print "    return 503;"}' conf/https.conf > "$stage/https.maintenance"
grep -q 'return 503;' "$stage/https.maintenance"
assert_idle
maintenance=true
replace "$stage/https.maintenance" conf/https.conf
reload
for i in {1..15}; do [[ $(status /) == 503 ]] && break; sleep 1; done
[[ $(status /) == 503 ]]
api_stopped=true
docker compose stop -t 30 api
assert_idle
[[ -z $(sql -e "SELECT ID FROM information_schema.processlist WHERE USER='activity_app' AND ID<>CONNECTION_ID()") ]]
mysql_root mysqldump -uroot "${dump_args[@]}" | gzip -c > "$backup/business.sql.gz"
gzip -t "$backup/business.sql.gz"
gzip -cd "$backup/business.sql.gz" | sha256sum > "$backup/business.raw.sha256"
tar -czf "$backup/uploads.tar.gz" uploads
gzip -t "$backup/uploads.tar.gz"
tar -dzf "$backup/uploads.tar.gz" > /dev/null
(cd "$backup"; sha256sum business.sql.gz > business.sql.gz.sha256; sha256sum -c business.sql.gz.sha256 >/dev/null;
  find . -type f ! -name release.sha256 -print0 | sort -z | xargs -0 sha256sum > release.sha256;
  sha256sum -c release.sha256 >/dev/null)
gzip -cd "$backup/business.sql.gz" | docker exec -i "$clone" mysql -uroot --batch
docker exec "$clone" mysqldump -uroot "${dump_args[@]}" | sha256sum | cmp - "$backup/business.raw.sha256"
verified=true
echo "Database restore replay and uploads verified at $backup"
# Compare exact ordered ordinary row streams (including NULL values) in all nine tables.
snapshot() {
  local run=$1 before=$2 table key cols where
  for pair in administrator:id activity_type:id activity:id activity_attachment:id registration:id \
      checkin_setting:activity_id checkin_record:registration_id checkin_token:token_hash checkin_operation_log:id; do
    table=${pair%:*}; key=${pair#*:}; where='1'
    if [[ $before == yes ]]; then
      case "$table" in
        activity) where='demo_scenario IS NULL';;
        checkin_record) where='registration_id IN (SELECT r.id FROM registration r JOIN activity a ON a.id=r.activity_id WHERE a.demo_scenario IS NULL)';;
        activity_attachment|registration|checkin_setting|checkin_token|checkin_operation_log)
          where='activity_id IN (SELECT a.id FROM activity a WHERE a.demo_scenario IS NULL)';;
      esac
    fi
    cols=$("$run" -e "SELECT GROUP_CONCAT(CONCAT(CHAR(96),column_name,CHAR(96)) ORDER BY ordinal_position) FROM information_schema.columns
      WHERE table_schema=DATABASE() AND table_name='$table' AND column_name<>'demo_scenario'")
    printf '%s ' "$table"
    "$run" -e "SET time_zone='+00:00'; SELECT $cols FROM $table WHERE $where ORDER BY $key" | sha256sum
  done
}
before=no
[[ $(sql -e "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='activity' AND column_name='demo_scenario'") == 0 ]] || before=yes
snapshot sql "$before" > "$backup/normal.before"
{ echo 'SET @retire007_verified_backup=1;'; cat "$stage/007_retire_activity_demos.sql"; } | clone_sql > "$backup/clone-counts"
[[ $(clone_sql < "$stage/verify-v007.sql") == OK:007 ]]
snapshot clone_sql no | cmp - "$backup/normal.before"
remove_clone
db_touched=true
{ echo 'SET @retire007_verified_backup=1;'; cat "$stage/007_retire_activity_demos.sql"; } | sql > "$backup/migrated-counts"
cmp "$backup/clone-counts" "$backup/migrated-counts"
[[ $(sql < "$stage/verify-v007.sql") == OK:007 ]]
snapshot sql no | cmp - "$backup/normal.before"
cat "$backup/migrated-counts"
echo 'Verified all nine business tables, 67 fields, 13 foreign keys, 2 check-in triggers, and byte-identical normal rows.'
for f in activity.jar compose.yaml schema.sql grants.sql bootstrap.sh https.template; do replace "$stage/$f" "$f"; done
replace "$stage/https.checked" https.ready
static "$stage/dist"
docker compose up -d --no-deps --force-recreate api
await_api
# Switch config at the commit point. After traffic may have resumed, never restore
# the pre-migration DB automatically (that would erase writes since reopening).
replace https.ready conf/https.conf
docker compose exec -T web nginx -t
commit=true
docker compose exec -T web nginx -s reload
for i in {1..15}; do [[ $(status /) == 200 ]] && break; sleep 1; done
[[ $(status /) == 200 ]]
[[ $(status /api/auth/csrf) == 200 ]]
[[ $(status /api/activities) == 401 ]]
[[ $(status /api/public/activities/invalid) == 404 ]]
echo "Published v007 from $(basename "$stage"); verified backup $backup"
sha256sum activity.jar dist/index.html
