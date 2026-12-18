-- MySQL 8.0.16+. Back up the selected formal database before applying. Never move legacy demo rows.
SET SESSION lock_wait_timeout = 10;
SET @demo_marker_ddl = IF(
  EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = DATABASE()
          AND table_name = 'activity' AND column_name = 'demo_scenario'),
  'SELECT demo_scenario FROM activity LIMIT 0',
  'ALTER TABLE activity ADD COLUMN demo_scenario VARCHAR(16) NULL DEFAULT NULL, ALGORITHM=INSTANT'
);
PREPARE add_demo_marker FROM @demo_marker_ddl;
EXECUTE add_demo_marker;
DEALLOCATE PREPARE add_demo_marker;
-- Even the prior app must not be able to publish a new demonstration to participants.
SET @demo_guard_ddl = IF(
  EXISTS (SELECT 1 FROM information_schema.table_constraints WHERE table_schema=DATABASE()
          AND table_name='activity' AND constraint_name='chk_activity_demo_private'
          AND constraint_type='CHECK' AND enforced='YES'),
  'SELECT demo_scenario FROM activity LIMIT 0',
  'ALTER TABLE activity ADD CONSTRAINT chk_activity_demo_private CHECK
     (demo_scenario IS NULL OR (demo_scenario IN (''seat'', ''edit'') AND public_code IS NULL))'
);
PREPARE add_demo_guard FROM @demo_guard_ddl;
EXECUTE add_demo_guard;
DEALLOCATE PREPARE add_demo_guard;
CREATE TABLE IF NOT EXISTS activity_demo_round (
  activity_id BIGINT NOT NULL PRIMARY KEY,
  owner_username VARCHAR(50) NOT NULL,
  scenario VARCHAR(16) NOT NULL,
  round_id CHAR(36) CHARACTER SET ascii NOT NULL UNIQUE,
  phase VARCHAR(24) NOT NULL,
  state JSON NOT NULL,
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  CONSTRAINT fk_demo_round_activity FOREIGN KEY (activity_id) REFERENCES activity(id),
  CONSTRAINT chk_demo_round_scenario CHECK (scenario IN ('seat','edit'))
) ENGINE=InnoDB;
