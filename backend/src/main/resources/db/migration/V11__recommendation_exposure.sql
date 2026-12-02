CREATE TABLE recommendation_exposure (
 id CHAR(36) CHARACTER SET ascii PRIMARY KEY,user_id BIGINT NOT NULL,course_id BIGINT NOT NULL,
 rank_no INT NOT NULL, model_version VARCHAR(64) NOT NULL, model_batch_id BIGINT NULL, reason VARCHAR(255) NOT NULL,
 issued_at DATETIME(3) NOT NULL, shown_at DATETIME(3) NULL, clicked_at DATETIME(3) NULL, started_at DATETIME(3) NULL,
 INDEX(user_id,course_id,clicked_at), FOREIGN KEY(user_id) REFERENCES app_user(id),
 FOREIGN KEY(course_id) REFERENCES course(id), FOREIGN KEY(model_batch_id) REFERENCES recommendation_batch(id)
);
