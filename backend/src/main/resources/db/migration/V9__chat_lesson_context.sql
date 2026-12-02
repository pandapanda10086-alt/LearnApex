ALTER TABLE chat_session
 ADD COLUMN lesson_id BIGINT NULL,
 ADD FOREIGN KEY(lesson_id) REFERENCES lesson(id);
