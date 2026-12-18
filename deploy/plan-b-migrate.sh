#!/bin/bash
# Invoked under the release lock. Back up and migrate ONLY the business DB.
set -Eeuo pipefail
umask 077
stage=$(cd "$(dirname "$0")" && pwd -P)
backup=$(realpath -e -- "${1:?verified release backup directory required}")
[[ "$stage" =~ ^/opt/activity/releases/[0-9a-f]+$ ]]
[[ "$backup" =~ ^/opt/activity/backups/[0-9TZ]+-[0-9a-f]+$ ]]
cd /opt/activity
test -s "$stage/004_activity_demos.sql"
test -s "$stage/005_demo_operation_epoch.sql"
test -s "$stage/006_manual_attendance.sql"
test -s "$stage/verify-manual-attendance.sql"
db=student_activity_management
mysql_root() {
  docker compose exec -T db sh -ec '
    export MYSQL_PWD="${MYSQL_ROOT_PASSWORD:?}"
    exec "$@"
  ' sh "$@"
}
base=$(mysql_root mysql -uroot --batch --skip-column-names "$db" -e "
 SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE()
 AND table_name IN ('activity','checkin_setting') AND column_name='version'
 AND column_type='bigint' AND is_nullable='NO' AND column_default='1';")
[[ "$base" == 2 ]]
dump="$backup/$db.before-v006.sql.gz"
test ! -e "$dump"
mysql_root mysqldump -uroot --default-character-set=utf8mb4 --single-transaction --skip-lock-tables --no-tablespaces --set-gtid-purged=OFF --hex-blob --databases "$db" | gzip -c > "$dump.pending"
gzip -t "$dump.pending"
gzip -cd "$dump.pending" | tail -n 4 | grep -q '^-- Dump completed'
mv -T "$dump.pending" "$dump"
(cd "$backup"; sha256sum "$db.before-v006.sql.gz" > "$db.before-v006.sha256"; sha256sum -c "$db.before-v006.sha256" >/dev/null)
echo "Verified formal database backup, legacy demo database not touched."
mysql_root mysql -uroot --batch "$db" < "$stage/004_activity_demos.sql" >/dev/null
mysql_root mysql -uroot --batch "$db" < "$stage/005_demo_operation_epoch.sql" >/dev/null
epoch=$(mysql_root mysql -uroot --batch --skip-column-names "$db" -e "
 SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE()
 AND table_name='activity_demo_round' AND column_name='operation_epoch'
 AND column_type='bigint' AND is_nullable='NO' AND column_default='0';")
[[ "$epoch" == 1 ]]
echo "Verified operation epoch without resetting prior rounds."
shape=$(mysql_root mysql -uroot --batch --skip-column-names "$db" -e "
 SELECT CONCAT(
  (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='activity'
      AND column_name='demo_scenario' AND column_type='varchar(16)' AND is_nullable='YES' AND column_default IS NULL),
  ':',
  (SELECT COUNT(*) FROM information_schema.table_constraints WHERE table_schema=DATABASE() AND table_name='activity'
      AND constraint_name='chk_activity_demo_private' AND constraint_type='CHECK' AND enforced='YES'),
  ':',
  (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='activity_demo_round'
      AND column_name IN ('activity_id','owner_username','scenario','round_id','phase','state','updated_at')),
  ':',
  (SELECT COUNT(*) FROM information_schema.key_column_usage WHERE table_schema=DATABASE() AND table_name='activity_demo_round'
      AND constraint_name='PRIMARY' AND column_name='activity_id'),
  ':',
  (SELECT COUNT(*) FROM information_schema.key_column_usage WHERE table_schema=DATABASE() AND table_name='activity_demo_round'
      AND constraint_name='fk_demo_round_activity' AND referenced_table_name='activity' AND referenced_column_name='id'),
  ':',
  (SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='activity_demo_round'
      AND column_name='round_id' AND non_unique=0 AND seq_in_index=1)
 );")
[[ "$shape" == '1:1:7:1:1:1' ]]
echo "Verified private demo marker and round state in the formal database."
mysql_root mysql -uroot --batch "$db" < "$stage/006_manual_attendance.sql" >/dev/null
shape=$(mysql_root mysql -uroot --batch --skip-column-names "$db" < "$stage/verify-manual-attendance.sql")
[[ "$shape" == 'OK:006' ]] || { echo "Unexpected v006 schema or check-in guards; refusing release." >&2; exit 1; }
echo "Verified v006 attribution, independent restrictions, audit and legacy scan guards."
