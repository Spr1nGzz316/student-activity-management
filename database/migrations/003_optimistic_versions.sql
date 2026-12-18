-- MySQL 8.0.16+; select and back up the intended schema first.
-- Both ALTERs are additive and instant. Older app versions can omit the columns.
-- An interrupted run can be repeated; do not drop columns or reset version counters.
SET SESSION lock_wait_timeout = 10;
SET @activity_version = IF(
  EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = DATABASE()
          AND table_name = 'activity' AND column_name = 'version'),
  'SELECT version FROM activity LIMIT 0',
  'ALTER TABLE activity ADD COLUMN version BIGINT NOT NULL DEFAULT 1, ALGORITHM=INSTANT'
);
PREPARE add_activity_version FROM @activity_version;
EXECUTE add_activity_version;
DEALLOCATE PREPARE add_activity_version;
SET @checkin_version = IF(
  EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = DATABASE()
          AND table_name = 'checkin_setting' AND column_name = 'version'),
  'SELECT version FROM checkin_setting LIMIT 0',
  'ALTER TABLE checkin_setting ADD COLUMN version BIGINT NOT NULL DEFAULT 1, ALGORITHM=INSTANT'
);
PREPARE add_checkin_version FROM @checkin_version;
EXECUTE add_checkin_version;
DEALLOCATE PREPARE add_checkin_version;
