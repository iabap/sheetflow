CREATE TABLE flow_draft (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    subject_id BIGINT NOT NULL,
    owner_by VARCHAR(64) NOT NULL,
    title VARCHAR(80) NOT NULL DEFAULT '',
    base_template_id BIGINT NULL,
    base_revision INT NOT NULL DEFAULT 0,
    choice VARCHAR(32) NOT NULL DEFAULT 'import',
    visibility VARCHAR(16) NOT NULL DEFAULT 'SHARED',
    description VARCHAR(400) NOT NULL DEFAULT '',
    plan_json JSON NOT NULL,
    chat_json MEDIUMTEXT NULL,
    files_json JSON NOT NULL,
    assistant_open BOOLEAN NOT NULL DEFAULT FALSE,
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    INDEX ix_flow_draft_owner_subject (owner_by, subject_id, updated_at),
    FOREIGN KEY (subject_id) REFERENCES subject(id)
);
