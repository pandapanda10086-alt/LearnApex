CREATE TABLE knowledge_mastery (
 user_id BIGINT NOT NULL, knowledge_id BIGINT NOT NULL, probability DOUBLE NOT NULL DEFAULT 0.25,
 evidence_count INT NOT NULL DEFAULT 0, model_version VARCHAR(32) NOT NULL,
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(user_id,knowledge_id), FOREIGN KEY(user_id) REFERENCES app_user(id),
 FOREIGN KEY(knowledge_id) REFERENCES knowledge_point(id)
);
CREATE TABLE mastery_change (
 user_id BIGINT NOT NULL, knowledge_id BIGINT NOT NULL, event_key VARCHAR(100) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 correct BOOLEAN NOT NULL, before_probability DOUBLE NOT NULL, after_probability DOUBLE NOT NULL,
 model_version VARCHAR(32) NOT NULL, created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(user_id,knowledge_id,event_key), INDEX(user_id,created_at),
 FOREIGN KEY(user_id,knowledge_id) REFERENCES knowledge_mastery(user_id,knowledge_id)
);
CREATE TABLE review_card (
 user_id BIGINT NOT NULL, version_id BIGINT NOT NULL, repetitions INT NOT NULL DEFAULT 0,
 interval_days INT NOT NULL DEFAULT 0, ease DOUBLE NOT NULL DEFAULT 2.5,
 due_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(user_id,version_id), INDEX(user_id,due_at),
 FOREIGN KEY(user_id) REFERENCES app_user(id), FOREIGN KEY(version_id) REFERENCES question_version(id)
);
CREATE TABLE review_attempt (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL, card_version_id BIGINT NOT NULL,
 shown_version_id BIGINT NOT NULL, selection JSON NULL, correct BOOLEAN NULL, due_after DATETIME(3) NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY(id,user_id), FOREIGN KEY(user_id,card_version_id) REFERENCES review_card(user_id,version_id),
 FOREIGN KEY(shown_version_id) REFERENCES question_version(id)
);
ALTER TABLE assessment_build ADD COLUMN mode VARCHAR(16) NOT NULL DEFAULT 'ADAPTIVE';

CREATE TABLE notification (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL,
 event_key VARCHAR(100) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, title VARCHAR(200) NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), read_at DATETIME(3) NULL,
 UNIQUE(user_id,event_key), INDEX(user_id,id), FOREIGN KEY(user_id) REFERENCES app_user(id)
);
