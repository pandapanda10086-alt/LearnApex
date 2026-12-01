CREATE TABLE resource (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  lesson_id BIGINT NOT NULL,
  title VARCHAR(120) NOT NULL,
  url VARCHAR(2048) NOT NULL,
  state VARCHAR(24) NOT NULL DEFAULT 'DRAFT' CHECK (state IN ('DRAFT','PUBLISHED','ARCHIVED')),
  INDEX (lesson_id,state),
  FOREIGN KEY (lesson_id) REFERENCES lesson(id)
);

CREATE TABLE learning_event (
  user_id BIGINT NOT NULL,
  event_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  lesson_id BIGINT NOT NULL,
  progress TINYINT UNSIGNED NOT NULL CHECK (progress <= 100),
  receipt CHAR(36) NOT NULL,
  occurred_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (user_id,event_key),
  FOREIGN KEY (user_id) REFERENCES app_user(id),
  FOREIGN KEY (lesson_id) REFERENCES lesson(id)
);

CREATE TABLE lesson_progress (
  user_id BIGINT NOT NULL,
  lesson_id BIGINT NOT NULL,
  progress TINYINT UNSIGNED NOT NULL CHECK (progress <= 100),
  last_at DATETIME(3) NOT NULL,
  PRIMARY KEY (user_id,lesson_id),
  FOREIGN KEY (user_id) REFERENCES app_user(id),
  FOREIGN KEY (lesson_id) REFERENCES lesson(id)
);
