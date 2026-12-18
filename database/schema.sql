-- 在空的 student_activity_management 数据库中执行一次
SET NAMES utf8mb4;

CREATE TABLE administrator (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  username VARCHAR(50) NOT NULL UNIQUE,
  password_hash VARCHAR(255) NOT NULL,
  display_name VARCHAR(50) NOT NULL
) ENGINE=InnoDB;

CREATE TABLE activity_type (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  name VARCHAR(50) NOT NULL UNIQUE
) ENGINE=InnoDB;
INSERT INTO activity_type(name) VALUES ('讲座'),('宣讲会'),('就业指导');

CREATE TABLE activity (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  administrator_id BIGINT NOT NULL,
  type_id BIGINT NOT NULL,
  name VARCHAR(100) NOT NULL,
  description TEXT NOT NULL,
  start_time DATETIME NOT NULL,
  end_time DATETIME NOT NULL,
  location VARCHAR(200) NOT NULL,
  registration_deadline DATETIME NOT NULL,
  capacity INT NOT NULL CHECK (capacity > 0),
  live_url VARCHAR(500),
  public_code VARCHAR(64) UNIQUE,
  published_at DATETIME,
  page_expires_at DATETIME,
  deleted_at DATETIME,
  version BIGINT NOT NULL DEFAULT 1,
  demo_scenario VARCHAR(16) NULL DEFAULT NULL,
  CONSTRAINT chk_activity_demo_private CHECK (demo_scenario IS NULL OR (demo_scenario IN ('seat','edit') AND public_code IS NULL)),
  INDEX(start_time), INDEX(published_at),
  FOREIGN KEY (administrator_id) REFERENCES administrator(id),
  FOREIGN KEY (type_id) REFERENCES activity_type(id),
  CHECK (end_time > start_time),
  CHECK (registration_deadline <= start_time)
) ENGINE=InnoDB;

CREATE TABLE activity_attachment (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  activity_id BIGINT NOT NULL,
  file_name VARCHAR(255) NOT NULL,
  file_url VARCHAR(500) NOT NULL,
  FOREIGN KEY (activity_id) REFERENCES activity(id)
) ENGINE=InnoDB;

CREATE TABLE registration (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  activity_id BIGINT NOT NULL,
  participant_name VARCHAR(50) NOT NULL,
  phone VARCHAR(20) NOT NULL,
  college VARCHAR(100) NOT NULL,
  registered_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  self_checkin_blocked TINYINT NOT NULL DEFAULT 0,
  checkin_version BIGINT NOT NULL DEFAULT 0,
  UNIQUE (activity_id, phone),
  FOREIGN KEY (activity_id) REFERENCES activity(id)
) ENGINE=InnoDB;

CREATE TABLE checkin_setting (
  activity_id BIGINT PRIMARY KEY,
  opens_at DATETIME NOT NULL,
  closes_at DATETIME NOT NULL,
  latitude DECIMAL(9,6) NOT NULL CHECK (latitude BETWEEN -90 AND 90),
  longitude DECIMAL(9,6) NOT NULL CHECK (longitude BETWEEN -180 AND 180),
  radius_meters INT NOT NULL CHECK (radius_meters > 0),
  enabled BOOLEAN NOT NULL DEFAULT FALSE,
  refresh_interval_seconds SMALLINT UNSIGNED NOT NULL DEFAULT 30,
  version BIGINT NOT NULL DEFAULT 1,
  CONSTRAINT chk_checkin_refresh_interval CHECK (refresh_interval_seconds IN (15, 30, 60, 120)),
  FOREIGN KEY (activity_id) REFERENCES activity(id),
  CHECK (closes_at > opens_at)
) ENGINE=InnoDB;

CREATE TABLE checkin_record (
  registration_id BIGINT PRIMARY KEY,
  checked_in_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  checkin_method VARCHAR(16) NOT NULL DEFAULT 'SCAN',
  operator_administrator_id BIGINT NULL,
  CONSTRAINT fk_ci_record_operator FOREIGN KEY (operator_administrator_id) REFERENCES administrator(id),
  FOREIGN KEY (registration_id) REFERENCES registration(id)
) ENGINE=InnoDB;

CREATE TABLE checkin_token (
  token_hash CHAR(64) PRIMARY KEY,
  activity_id BIGINT NOT NULL,
  expires_at DATETIME NOT NULL,
  used_at DATETIME,
  INDEX(expires_at),
  FOREIGN KEY (activity_id) REFERENCES checkin_setting(activity_id)
) ENGINE=InnoDB;

CREATE TABLE activity_demo_round (
  activity_id BIGINT NOT NULL PRIMARY KEY,
  owner_username VARCHAR(50) NOT NULL,
  scenario VARCHAR(16) NOT NULL,
  round_id CHAR(36) CHARACTER SET ascii NOT NULL UNIQUE,
  phase VARCHAR(24) NOT NULL,
  state JSON NOT NULL,
  operation_epoch BIGINT NOT NULL DEFAULT 0,
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  CONSTRAINT fk_demo_round_activity FOREIGN KEY (activity_id) REFERENCES activity(id),
  CONSTRAINT chk_demo_round_scenario CHECK (scenario IN ('seat','edit'))
) ENGINE=InnoDB;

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
