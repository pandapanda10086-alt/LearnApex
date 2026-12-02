ALTER TABLE app_user ADD COLUMN email VARCHAR(254) NULL, ADD UNIQUE KEY(email);
CREATE TABLE email_challenge (
 digest CHAR(64) CHARACTER SET ascii PRIMARY KEY, purpose VARCHAR(16) NOT NULL,
 email VARCHAR(254) NOT NULL, username VARCHAR(64) NULL, password_hash VARCHAR(100) NULL,
 user_id BIGINT NULL, session_epoch INT NULL, expires_at DATETIME(3) NOT NULL,
 INDEX(email,purpose,expires_at), FOREIGN KEY(user_id) REFERENCES app_user(id)
);
