-- MySQL 8.0.16+. Applies only to the formal database after v004, with a verified backup.
-- Existing rounds start at epoch 0; retrying does not reset epochs or round state.
SET SESSION lock_wait_timeout = 10;
SET @demo_epoch_ddl = IF(
  EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = DATABASE()
    AND table_name = 'activity_demo_round' AND column_name = 'operation_epoch'),
  'SELECT operation_epoch FROM activity_demo_round LIMIT 0',
  'ALTER TABLE activity_demo_round ADD COLUMN operation_epoch BIGINT NOT NULL DEFAULT 0, ALGORITHM=INSTANT'
);
PREPARE add_demo_epoch FROM @demo_epoch_ddl;
EXECUTE add_demo_epoch;
DEALLOCATE PREPARE add_demo_epoch;
