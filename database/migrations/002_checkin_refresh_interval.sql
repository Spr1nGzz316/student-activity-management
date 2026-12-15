-- MySQL 8.0.16+。先核对并备份当前库的 checkin_setting，再执行。旧版本仍可省略新列。
-- 单次 ALTER 与检查约束一起生效；重复运行不重置已保存的间隔。仅本连接限制元数据锁等待。
SET SESSION lock_wait_timeout = 10;
SET @checkin_ddl = IF(
  EXISTS (SELECT 1 FROM information_schema.columns
          WHERE table_schema = DATABASE() AND table_name = 'checkin_setting'
            AND column_name = 'refresh_interval_seconds'),
  'SELECT refresh_interval_seconds FROM checkin_setting LIMIT 0',
  'ALTER TABLE checkin_setting
     ADD COLUMN refresh_interval_seconds SMALLINT UNSIGNED NOT NULL DEFAULT 30,
     ADD CONSTRAINT chk_checkin_refresh_interval CHECK (refresh_interval_seconds IN (15, 30, 60, 120))'
);
PREPARE checkin_update FROM @checkin_ddl;
EXECUTE checkin_update;
DEALLOCATE PREPARE checkin_update;
SELECT column_type, is_nullable, column_default FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'checkin_setting'
  AND column_name = 'refresh_interval_seconds';
