CREATE TABLE assessment_build (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, course_id BIGINT NOT NULL, author_id BIGINT NOT NULL,
 title VARCHAR(120) NOT NULL, depth INT NOT NULL, duration_sec INT NOT NULL,
 input_digest CHAR(64) NOT NULL, input_data LONGTEXT NOT NULL,
 artifact LONGTEXT NULL, artifact_digest CHAR(64) NULL, algorithm_version VARCHAR(64) NULL,
 state VARCHAR(16) NOT NULL DEFAULT 'BUILDING', failure VARCHAR(300) NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 INDEX(course_id,id), FOREIGN KEY(course_id) REFERENCES course(id), FOREIGN KEY(author_id) REFERENCES app_user(id)
);
CREATE TABLE assessment_attempt (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, plan_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
 expires_at DATETIME(3) NOT NULL, branch VARCHAR(10) NOT NULL DEFAULT '',
 state VARCHAR(16) NOT NULL DEFAULT 'OPEN', report JSON NULL,
 UNIQUE(plan_id,user_id), INDEX(state,expires_at),
 FOREIGN KEY(plan_id) REFERENCES assessment_build(id), FOREIGN KEY(user_id) REFERENCES app_user(id)
);
CREATE TABLE assessment_answer (
 attempt_id BIGINT NOT NULL, step INT NOT NULL, version_id BIGINT NOT NULL,
 request_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 selection JSON NOT NULL, correct BOOLEAN NOT NULL,
 PRIMARY KEY(attempt_id,step), UNIQUE(attempt_id,request_key), UNIQUE(attempt_id,version_id),
 FOREIGN KEY(attempt_id) REFERENCES assessment_attempt(id), FOREIGN KEY(version_id) REFERENCES question_version(id)
);
