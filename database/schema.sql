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
  CONSTRAINT chk_checkin_refresh_interval CHECK (refresh_interval_seconds IN (15, 30, 60, 120)),
  FOREIGN KEY (activity_id) REFERENCES activity(id),
  CHECK (closes_at > opens_at)
) ENGINE=InnoDB;

CREATE TABLE checkin_record (
  registration_id BIGINT PRIMARY KEY,
  checked_in_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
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
