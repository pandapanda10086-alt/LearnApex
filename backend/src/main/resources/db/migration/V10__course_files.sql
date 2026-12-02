ALTER TABLE resource ADD COLUMN file_name VARCHAR(180) NULL, ADD COLUMN file_type VARCHAR(50) NULL;
CREATE TABLE resource_upload (
 resource_id BIGINT PRIMARY KEY, bytes MEDIUMBLOB NOT NULL,
 FOREIGN KEY(resource_id) REFERENCES resource(id)
);
