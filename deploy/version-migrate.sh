#!/bin/bash
# Called by the locked release script. Only backs up and adds columns; never restores a live DB.
set -Eeuo pipefail
umask 077
stage=$(cd "$(dirname "$0")" && pwd -P)
backup=$(realpath -e -- "${1:?required verified release backup directory}")
[[ "$stage" =~ ^/opt/activity/releases/[0-9a-f]+$ ]]
[[ "$backup" =~ ^/opt/activity/backups/[0-9TZ]+-[0-9a-f]+$ ]]
cd /opt/activity
test -s "$stage/003_optimistic_versions.sql"
command -v gzip >/dev/null
declare -a services=(db race-demo-db)
declare -a databases=(student_activity_management activity_race_demo)
mysql_root() {
  local svc="$1"; shift
  docker compose exec -T "$svc" sh -ec '
    if [ -n "${MYSQL_ROOT_PASSWORD_FILE:-}" ]; then MYSQL_PWD=$(cat "$MYSQL_ROOT_PASSWORD_FILE");
    else MYSQL_PWD=${MYSQL_ROOT_PASSWORD:?}; fi
    export MYSQL_PWD
    exec "$@"
  ' sh "$@"
}
for i in 0 1; do
  svc="${services[i]}"
  db="${databases[i]}"
  cols=$(mysql_root "$svc" mysql -uroot --batch --skip-column-names "$db"     -e "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND
      ((table_name='activity' AND column_name='id') OR (table_name='checkin_setting' AND column_name='refresh_interval_seconds'));")
  [[ "$cols" == 2 ]]
  sql="$backup/$db.before-v003.sql.gz"
  test ! -e "$sql"
  mysql_root "$svc" mysqldump -uroot --default-character-set=utf8mb4 --single-transaction --skip-lock-tables     --no-tablespaces --set-gtid-purged=OFF --hex-blob --databases "$db" | gzip -c > "$sql.pending"
  gzip -t "$sql.pending"
  gzip -cd "$sql.pending" | tail -n 4 | grep -q '^-- Dump completed'
  mv -T "$sql.pending" "$sql"
  (cd "$backup"; sha256sum "$db.before-v003.sql.gz" > "$db.before-v003.sha256")
  echo "Verified compressed database backup: $db"
done
# Back up and verify BOTH dumps before altering either database.
for i in 0 1; do
  svc="${services[i]}"
  db="${databases[i]}"
  mysql_root "$svc" mysql -uroot --batch "$db" < "$stage/003_optimistic_versions.sql" >/dev/null
  cols=$(mysql_root "$svc" mysql -uroot --batch --skip-column-names "$db"     -e "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND
      table_name IN ('activity','checkin_setting') AND column_name='version' AND
      column_type='bigint' AND is_nullable='NO' AND column_default='1';")
  [[ "$cols" == 2 ]]
  echo "Verified optimistic version columns: $db"
done
