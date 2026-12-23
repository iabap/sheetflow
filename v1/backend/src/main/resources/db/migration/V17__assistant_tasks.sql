CREATE TABLE assistant_task (
    id CHAR(36) PRIMARY KEY,
    actor VARCHAR(128) NOT NULL,
    subject_code VARCHAR(64) NOT NULL,
    status VARCHAR(20) NOT NULL,
    snapshot MEDIUMTEXT,
    resume_data MEDIUMTEXT,
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    INDEX ix_assistant_updated(updated_at)
);
