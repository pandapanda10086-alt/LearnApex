CREATE TABLE learning_class (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, course_id BIGINT NOT NULL, teacher_id BIGINT NOT NULL, name VARCHAR(120) NOT NULL,
 UNIQUE(course_id,name), INDEX(teacher_id,course_id), FOREIGN KEY(course_id) REFERENCES course(id),
 FOREIGN KEY(teacher_id) REFERENCES app_user(id)
);
CREATE TABLE class_student (
 class_id BIGINT NOT NULL,user_id BIGINT NOT NULL,joined_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(class_id,user_id),FOREIGN KEY(class_id) REFERENCES learning_class(id),FOREIGN KEY(user_id) REFERENCES app_user(id)
);
ALTER TABLE assessment_answer ADD COLUMN answered_at DATETIME(3) NULL;
