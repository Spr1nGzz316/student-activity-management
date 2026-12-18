-- MySQL 8.0.29+/8.4. Additive and restartable; never resets records, bans or versions.
-- The publisher checks the business-only snapshot before running this file.
-- Lock order in application: activity, registration, then checkin_record.
SET @ci_stmt = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='registration' AND COLUMN_NAME='self_checkin_blocked'), 'DO 0', 'ALTER TABLE registration ADD COLUMN self_checkin_blocked TINYINT NOT NULL DEFAULT 0');
PREPARE ci_ddl FROM @ci_stmt; EXECUTE ci_ddl; DEALLOCATE PREPARE ci_ddl;

SET @ci_stmt = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='registration' AND COLUMN_NAME='checkin_version'), 'DO 0', 'ALTER TABLE registration ADD COLUMN checkin_version BIGINT NOT NULL DEFAULT 0');
PREPARE ci_ddl FROM @ci_stmt; EXECUTE ci_ddl; DEALLOCATE PREPARE ci_ddl;

SET @ci_stmt = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='checkin_record' AND COLUMN_NAME='checkin_method'), 'DO 0', 'ALTER TABLE checkin_record ADD COLUMN checkin_method VARCHAR(16) NOT NULL DEFAULT ''SCAN''');
PREPARE ci_ddl FROM @ci_stmt; EXECUTE ci_ddl; DEALLOCATE PREPARE ci_ddl;

SET @ci_stmt = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='checkin_record' AND COLUMN_NAME='operator_administrator_id'), 'DO 0', 'ALTER TABLE checkin_record ADD COLUMN operator_administrator_id BIGINT NULL');
PREPARE ci_ddl FROM @ci_stmt; EXECUTE ci_ddl; DEALLOCATE PREPARE ci_ddl;

SET @ci_stmt = IF(EXISTS(SELECT 1 FROM information_schema.table_constraints WHERE CONSTRAINT_SCHEMA=DATABASE() AND TABLE_NAME='checkin_record' AND CONSTRAINT_NAME='fk_ci_record_operator' AND CONSTRAINT_TYPE='FOREIGN KEY'), 'DO 0', 'ALTER TABLE checkin_record ADD CONSTRAINT fk_ci_record_operator FOREIGN KEY (operator_administrator_id) REFERENCES administrator(id)');
PREPARE ci_ddl FROM @ci_stmt; EXECUTE ci_ddl; DEALLOCATE PREPARE ci_ddl;

CREATE TABLE IF NOT EXISTS checkin_operation_log (
    id BIGINT NOT NULL AUTO_INCREMENT,
    activity_id BIGINT NOT NULL,
    registration_id BIGINT NOT NULL,
    operator_administrator_id BIGINT NOT NULL,
    action VARCHAR(40) NOT NULL,
    operated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    before_checked_at DATETIME NULL,
    after_checked_at DATETIME NULL,
    before_checkin_method VARCHAR(16) NULL,
    after_checkin_method VARCHAR(16) NULL,
    before_operator_administrator_id BIGINT NULL,
    after_operator_administrator_id BIGINT NULL,
    before_self_checkin_blocked TINYINT NOT NULL,
    after_self_checkin_blocked TINYINT NOT NULL,
    before_version BIGINT NOT NULL,
    after_version BIGINT NOT NULL,
    PRIMARY KEY (id),
    KEY idx_ci_log_registration (registration_id, id),
    KEY idx_ci_log_activity (activity_id, id),
    CONSTRAINT fk_ci_log_registration FOREIGN KEY (registration_id) REFERENCES registration(id),
    CONSTRAINT fk_ci_log_activity FOREIGN KEY (activity_id) REFERENCES activity(id),
    CONSTRAINT fk_ci_log_operator FOREIGN KEY (operator_administrator_id) REFERENCES administrator(id),
    CONSTRAINT fk_ci_log_prior_operator FOREIGN KEY (before_operator_administrator_id) REFERENCES administrator(id),
    CONSTRAINT fk_ci_log_next_operator FOREIGN KEY (after_operator_administrator_id) REFERENCES administrator(id)
) ENGINE=InnoDB;
DELIMITER $$
CREATE TRIGGER IF NOT EXISTS checkin_guard_blocked_scan BEFORE INSERT ON checkin_record
FOR EACH ROW
BEGIN
    DECLARE blocked TINYINT DEFAULT NULL;
    IF NEW.checkin_method = 'SCAN' AND NEW.operator_administrator_id IS NULL THEN
        SELECT self_checkin_blocked INTO blocked FROM registration
         WHERE id = NEW.registration_id FOR SHARE;
        IF blocked IS NULL OR blocked <> 0 THEN
            SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Autonomous check-in unavailable';
        END IF;
    ELSEIF NEW.checkin_method <> 'MANUAL' OR NEW.operator_administrator_id IS NULL THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Invalid check-in provenance';
    END IF;
END$$
DELIMITER ;

DELIMITER $$
CREATE TRIGGER IF NOT EXISTS checkin_version_after_scan AFTER INSERT ON checkin_record
FOR EACH ROW
BEGIN
    IF NEW.checkin_method = 'SCAN' THEN
        UPDATE registration SET checkin_version = checkin_version + 1
         WHERE id = NEW.registration_id;
    END IF;
END$$
DELIMITER ;
