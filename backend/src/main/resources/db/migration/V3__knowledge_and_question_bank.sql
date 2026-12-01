CREATE TABLE knowledge_point (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, course_id BIGINT NOT NULL,
 code VARCHAR(64) NOT NULL, name VARCHAR(120) NOT NULL, description TEXT NOT NULL,
 UNIQUE(course_id,code), FOREIGN KEY(course_id) REFERENCES course(id)
);
CREATE TABLE question (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, course_id BIGINT NOT NULL,
 active_version_id BIGINT NULL, FOREIGN KEY(course_id) REFERENCES course(id)
);
CREATE TABLE question_version (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, question_id BIGINT NOT NULL, version INT NOT NULL,
 author_id BIGINT NOT NULL, reviewer_id BIGINT NULL, reviewed_at DATETIME(3) NULL,
 state VARCHAR(24) NOT NULL DEFAULT 'DRAFT',
 type VARCHAR(12) NOT NULL, stem TEXT NOT NULL, options JSON NOT NULL, answer JSON NOT NULL,
 explanation TEXT NOT NULL, difficulty TINYINT NOT NULL, review_note TEXT NULL,
 UNIQUE(question_id,version), FOREIGN KEY(question_id) REFERENCES question(id),
 FOREIGN KEY(author_id) REFERENCES app_user(id), FOREIGN KEY(reviewer_id) REFERENCES app_user(id),
 CHECK(difficulty BETWEEN 1 AND 5), CHECK(type IN ('SINGLE','MULTIPLE','JUDGMENT')),
 CHECK(state IN ('DRAFT','PENDING','APPROVED','REJECTED','PUBLISHED'))
);
ALTER TABLE question ADD FOREIGN KEY(active_version_id) REFERENCES question_version(id);
CREATE TABLE question_combo (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, question_version_id BIGINT NOT NULL, ordinal INT NOT NULL,
 UNIQUE(question_version_id,ordinal), FOREIGN KEY(question_version_id) REFERENCES question_version(id)
);
CREATE TABLE question_combo_item (
 combo_id BIGINT NOT NULL, knowledge_id BIGINT NOT NULL, PRIMARY KEY(combo_id,knowledge_id),
 FOREIGN KEY(combo_id) REFERENCES question_combo(id), FOREIGN KEY(knowledge_id) REFERENCES knowledge_point(id)
);
