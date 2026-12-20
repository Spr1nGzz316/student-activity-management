-- Read-only release gate. Wrong/existing trigger with the same name must not pass.
WITH expected AS (
  SELECT 'registration' AS t, 'self_checkin_blocked' AS c, 'tinyint' AS type_name, 'NO' AS nullable, '0' AS defval
  UNION ALL
  SELECT 'registration', 'checkin_version', 'bigint', 'NO', '0'
  UNION ALL
  SELECT 'checkin_record', 'checkin_method', 'varchar(16)', 'NO', 'SCAN'
  UNION ALL
  SELECT 'checkin_record', 'operator_administrator_id', 'bigint', 'YES', NULL
  UNION ALL
  SELECT 'checkin_operation_log', 'id', 'bigint', 'NO', NULL
  UNION ALL
  SELECT 'checkin_operation_log', 'activity_id', 'bigint', 'NO', NULL
  UNION ALL
  SELECT 'checkin_operation_log', 'registration_id', 'bigint', 'NO', NULL
  UNION ALL
  SELECT 'checkin_operation_log', 'operator_administrator_id', 'bigint', 'NO', NULL
  UNION ALL
  SELECT 'checkin_operation_log', 'action', 'varchar(40)', 'NO', NULL
  UNION ALL
  SELECT 'checkin_operation_log', 'operated_at', 'datetime(6)', 'NO', 'CURRENT_TIMESTAMP(6)'
  UNION ALL
  SELECT 'checkin_operation_log', 'before_checked_at', 'datetime', 'YES', NULL
  UNION ALL
  SELECT 'checkin_operation_log', 'after_checked_at', 'datetime', 'YES', NULL
  UNION ALL
  SELECT 'checkin_operation_log', 'before_checkin_method', 'varchar(16)', 'YES', NULL
  UNION ALL
  SELECT 'checkin_operation_log', 'after_checkin_method', 'varchar(16)', 'YES', NULL
  UNION ALL
  SELECT 'checkin_operation_log', 'before_operator_administrator_id', 'bigint', 'YES', NULL
  UNION ALL
  SELECT 'checkin_operation_log', 'after_operator_administrator_id', 'bigint', 'YES', NULL
  UNION ALL
  SELECT 'checkin_operation_log', 'before_self_checkin_blocked', 'tinyint', 'NO', NULL
  UNION ALL
  SELECT 'checkin_operation_log', 'after_self_checkin_blocked', 'tinyint', 'NO', NULL
  UNION ALL
  SELECT 'checkin_operation_log', 'before_version', 'bigint', 'NO', NULL
  UNION ALL
  SELECT 'checkin_operation_log', 'after_version', 'bigint', 'NO', NULL
), refs AS (
  SELECT 'checkin_record' AS t, 'operator_administrator_id' AS c, 'administrator' AS parent_table
  UNION ALL
  SELECT 'checkin_operation_log', 'registration_id', 'registration'
  UNION ALL
  SELECT 'checkin_operation_log', 'activity_id', 'activity'
  UNION ALL
  SELECT 'checkin_operation_log', 'operator_administrator_id', 'administrator'
  UNION ALL
  SELECT 'checkin_operation_log', 'before_operator_administrator_id', 'administrator'
  UNION ALL
  SELECT 'checkin_operation_log', 'after_operator_administrator_id', 'administrator'
)
SELECT IF(
    NOT EXISTS (SELECT 1 FROM expected e LEFT JOIN information_schema.columns c
        ON c.table_schema=DATABASE() AND c.table_name=e.t AND c.column_name=e.c
       AND c.column_type=e.type_name AND c.is_nullable=e.nullable
       AND (BINARY c.column_default <=> BINARY e.defval) WHERE c.column_name IS NULL)
    AND NOT EXISTS (SELECT 1 FROM refs r LEFT JOIN information_schema.key_column_usage k
        ON k.table_schema=DATABASE() AND k.table_name=r.t AND k.column_name=r.c
       AND k.referenced_table_schema=DATABASE() AND k.referenced_table_name=r.parent_table
       AND k.referenced_column_name='id' WHERE k.column_name IS NULL)
    AND EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE()
        AND table_name='checkin_operation_log' AND index_name='PRIMARY' AND column_name='id')
    AND (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()
        AND table_type='BASE TABLE' AND table_name IN ('activity','activity_type','administrator',
            'activity_attachment','registration','checkin_setting','checkin_record','checkin_token',
            'checkin_operation_log') AND engine='InnoDB')=9
    AND (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE())=9
    AND (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE())=67
    AND (SELECT COUNT(*) FROM information_schema.referential_constraints WHERE constraint_schema=DATABASE())=13
    AND (SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE())=2
    AND NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='activity' AND column_name='demo_scenario')
    AND NOT EXISTS (SELECT 1 FROM information_schema.table_constraints WHERE table_schema=DATABASE() AND constraint_name='chk_activity_demo_private')
    AND EXISTS (SELECT 1 FROM information_schema.triggers t WHERE trigger_schema=DATABASE()
        AND event_object_table='checkin_record' AND trigger_name='checkin_guard_blocked_scan'
        AND event_manipulation='INSERT' AND action_timing='BEFORE' AND REGEXP_REPLACE(LOWER(t.action_statement),'[[:space:]]+', '') = REGEXP_REPLACE(LOWER('BEGIN
    DECLARE blocked TINYINT DEFAULT NULL;
    IF NEW.checkin_method = ''SCAN'' AND NEW.operator_administrator_id IS NULL THEN
        SELECT self_checkin_blocked INTO blocked FROM registration
         WHERE id = NEW.registration_id FOR SHARE;
        IF blocked IS NULL OR blocked <> 0 THEN
            SIGNAL SQLSTATE ''45000'' SET MESSAGE_TEXT = ''Autonomous check-in unavailable'';
        END IF;
    ELSEIF NEW.checkin_method <> ''MANUAL'' OR NEW.operator_administrator_id IS NULL THEN
        SIGNAL SQLSTATE ''45000'' SET MESSAGE_TEXT = ''Invalid check-in provenance'';
    END IF;
END'),'[[:space:]]+', ''))
    AND EXISTS (SELECT 1 FROM information_schema.triggers t WHERE trigger_schema=DATABASE()
        AND event_object_table='checkin_record' AND trigger_name='checkin_version_after_scan'
        AND event_manipulation='INSERT' AND action_timing='AFTER' AND REGEXP_REPLACE(LOWER(t.action_statement),'[[:space:]]+', '') = REGEXP_REPLACE(LOWER('BEGIN
    IF NEW.checkin_method = ''SCAN'' THEN
        UPDATE registration SET checkin_version = checkin_version + 1
         WHERE id = NEW.registration_id;
    END IF;
END'),'[[:space:]]+', '')),
    'OK:007', 'MISMATCH:007');
