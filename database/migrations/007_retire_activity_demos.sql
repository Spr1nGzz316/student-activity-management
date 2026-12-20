-- Run with the application stopped, in mysql batch mode (never --force).
-- The publisher holds the release lock and first verifies a restorable snapshot.
-- Applies to v006, to a v007 retry after DROP TABLE, and to the v007 fresh schema.
CREATE TEMPORARY TABLE _retire007_guard (ok TINYINT NOT NULL CHECK (ok = 1));
INSERT INTO _retire007_guard VALUES (IF(@retire007_verified_backup = 1,1,0));
SET @rounds = EXISTS(SELECT 1 FROM information_schema.tables
 WHERE table_schema=DATABASE() AND table_name='activity_demo_round' AND table_type='BASE TABLE');
SET @marker = EXISTS(SELECT 1 FROM information_schema.columns
 WHERE table_schema=DATABASE() AND table_name='activity' AND column_name='demo_scenario');
SET @privacy = EXISTS(SELECT 1 FROM information_schema.table_constraints
 WHERE table_schema=DATABASE() AND table_name='activity' AND constraint_name='chk_activity_demo_private'
 AND constraint_type='CHECK' AND enforced='YES');
INSERT INTO _retire007_guard VALUES (IF((NOT @rounds OR @marker) AND (@privacy = @marker),1,0));
INSERT INTO _retire007_guard SELECT IF(COUNT(*)=9+@rounds,1,0) FROM information_schema.tables
 WHERE table_schema=DATABASE() AND table_type='BASE TABLE' AND engine='InnoDB';
INSERT INTO _retire007_guard SELECT IF(COUNT(*)=9+@rounds,1,0) FROM information_schema.tables WHERE table_schema=DATABASE();
INSERT INTO _retire007_guard SELECT IF(COUNT(*)=13+@rounds,1,0) FROM information_schema.referential_constraints
 WHERE constraint_schema=DATABASE();
INSERT INTO _retire007_guard SELECT IF(COUNT(*)=0,1,0) FROM information_schema.referential_constraints
 WHERE unique_constraint_schema=DATABASE() AND constraint_schema<>DATABASE();

CREATE TEMPORARY TABLE _retire007_ids (id BIGINT PRIMARY KEY);
START TRANSACTION;
-- Both the private marker and matching round + owner establish provenance.
-- A dropped round table is an allowed retry only when NO marked rows survive.
SET @sql = CASE WHEN @rounds THEN
 'INSERT INTO _retire007_guard SELECT IF(COUNT(*)=0,1,0) FROM activity a
 LEFT JOIN activity_demo_round d ON d.activity_id=a.id
 LEFT JOIN administrator u ON u.id=a.administrator_id
 WHERE (a.demo_scenario IS NOT NULL OR d.activity_id IS NOT NULL)
 AND (NOT (a.demo_scenario <=> d.scenario) OR NOT (u.username <=> d.owner_username)
 OR a.demo_scenario NOT IN (''seat'',''edit'') OR a.public_code IS NOT NULL OR (a.published_at IS NOT NULL AND a.demo_scenario <> ''seat'')
 OR NOT (JSON_UNQUOTE(JSON_EXTRACT(d.state,''$.activityId'')) <=> CAST(a.id AS CHAR))
 OR NOT (JSON_UNQUOTE(JSON_EXTRACT(d.state,''$.scenario'')) <=> d.scenario)
 OR NOT (JSON_UNQUOTE(JSON_EXTRACT(d.state,''$.roundId'')) <=> d.round_id)
 OR NOT (JSON_UNQUOTE(JSON_EXTRACT(d.state,''$.phase'')) <=> d.phase))'
 WHEN @marker THEN
 'INSERT INTO _retire007_guard SELECT IF(COUNT(*)=0,1,0) FROM activity WHERE demo_scenario IS NOT NULL'
 ELSE 'DO 0' END;
PREPARE retire007_stmt FROM @sql; EXECUTE retire007_stmt; DEALLOCATE PREPARE retire007_stmt;
SET @sql=IF(@rounds,'INSERT INTO _retire007_ids SELECT activity_id FROM activity_demo_round','DO 0');
PREPARE retire007_stmt FROM @sql; EXECUTE retire007_stmt; DEALLOCATE PREPARE retire007_stmt;

-- Refuse cross-activity audit references instead of following them into normal records.
INSERT INTO _retire007_guard SELECT IF(COUNT(*)=0,1,0)
 FROM checkin_operation_log l JOIN registration r ON r.id=l.registration_id
 LEFT JOIN _retire007_ids a ON a.id=l.activity_id
 WHERE a.id IS NOT NULL AND r.activity_id<>l.activity_id;
INSERT INTO _retire007_guard SELECT IF(COUNT(*)=0,1,0)
 FROM checkin_operation_log l JOIN registration r ON r.id=l.registration_id
 JOIN _retire007_ids a ON a.id=r.activity_id WHERE r.activity_id<>l.activity_id;

SELECT 'marked_activities',COUNT(*) FROM _retire007_ids;
SELECT 'attachments',COUNT(*) FROM activity_attachment t JOIN _retire007_ids i ON i.id=t.activity_id;
SELECT 'registrations',COUNT(*) FROM registration t JOIN _retire007_ids i ON i.id=t.activity_id;
SELECT 'settings',COUNT(*) FROM checkin_setting t JOIN _retire007_ids i ON i.id=t.activity_id;
SELECT 'tokens',COUNT(*) FROM checkin_token t JOIN _retire007_ids i ON i.id=t.activity_id;
SELECT 'records',COUNT(*) FROM checkin_record t JOIN registration r ON r.id=t.registration_id JOIN _retire007_ids i ON i.id=r.activity_id;
SELECT 'audit',COUNT(*) FROM checkin_operation_log t JOIN _retire007_ids i ON i.id=t.activity_id;

DELETE t FROM checkin_operation_log t JOIN _retire007_ids i ON i.id=t.activity_id;
DELETE t FROM checkin_record t JOIN registration r ON r.id=t.registration_id JOIN _retire007_ids i ON i.id=r.activity_id;
DELETE t FROM checkin_token t JOIN _retire007_ids i ON i.id=t.activity_id;
DELETE t FROM checkin_setting t JOIN _retire007_ids i ON i.id=t.activity_id;
DELETE t FROM registration t JOIN _retire007_ids i ON i.id=t.activity_id;
DELETE t FROM activity_attachment t JOIN _retire007_ids i ON i.id=t.activity_id;
SET @sql=IF(@rounds,'DELETE t FROM activity_demo_round t JOIN _retire007_ids i ON i.id=t.activity_id','DO 0');
PREPARE retire007_stmt FROM @sql; EXECUTE retire007_stmt; DEALLOCATE PREPARE retire007_stmt;
DELETE t FROM activity t JOIN _retire007_ids i ON i.id=t.id;
SET @sql=IF(@marker,'INSERT INTO _retire007_guard SELECT IF(COUNT(*)=0,1,0) FROM activity WHERE demo_scenario IS NOT NULL','DO 0');
PREPARE retire007_stmt FROM @sql; EXECUTE retire007_stmt; DEALLOCATE PREPARE retire007_stmt;
COMMIT;
-- DDL commits implicitly. Run only after verifying the data transaction above.
DROP TABLE IF EXISTS activity_demo_round;
SET @sql=IF(@marker,'ALTER TABLE activity DROP CHECK chk_activity_demo_private, DROP COLUMN demo_scenario','DO 0');
PREPARE retire007_stmt FROM @sql; EXECUTE retire007_stmt; DEALLOCATE PREPARE retire007_stmt;
DROP TEMPORARY TABLE _retire007_ids, _retire007_guard;
