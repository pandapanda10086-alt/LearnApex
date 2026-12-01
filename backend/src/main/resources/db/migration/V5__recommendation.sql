CREATE TABLE recommendation_batch (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, state VARCHAR(16) NOT NULL,
 input_digest CHAR(64) NOT NULL, input_snapshot LONGTEXT NOT NULL, version VARCHAR(64) NULL, result LONGTEXT NULL,
 failure VARCHAR(255) NULL, created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 INDEX(state,id)
);


CREATE TABLE lesson_knowledge (
 lesson_id BIGINT NOT NULL, knowledge_id BIGINT NOT NULL,
 PRIMARY KEY(lesson_id,knowledge_id), FOREIGN KEY(lesson_id) REFERENCES lesson(id),
 FOREIGN KEY(knowledge_id) REFERENCES knowledge_point(id)
);
