CREATE TABLE flow_template (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    subject_id BIGINT NOT NULL,
    name VARCHAR(80) NOT NULL,
    revision INT NOT NULL,
    definition JSON NOT NULL,
    created_by VARCHAR(255) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uq_flow_revision(subject_id,name,revision),
    FOREIGN KEY (subject_id) REFERENCES subject(id)
);
