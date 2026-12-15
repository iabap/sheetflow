ALTER TABLE app_user ADD COLUMN session_version INT NOT NULL DEFAULT 1;
ALTER TABLE app_user ADD COLUMN all_subjects BOOLEAN NOT NULL DEFAULT TRUE;
CREATE TABLE app_user_subject (
    user_id BIGINT NOT NULL,
    subject_id BIGINT NOT NULL,
    PRIMARY KEY (user_id, subject_id),
    FOREIGN KEY (user_id) REFERENCES app_user(id) ON DELETE CASCADE,
    FOREIGN KEY (subject_id) REFERENCES subject(id) ON DELETE CASCADE
);

ALTER TABLE flow_template ADD COLUMN owner_by VARCHAR(64) NOT NULL DEFAULT '';
UPDATE flow_template f SET owner_by = COALESCE((
    SELECT first_version.created_by FROM (
        SELECT subject_id, name, created_by,
               ROW_NUMBER() OVER (PARTITION BY subject_id, name ORDER BY revision) AS pos
        FROM flow_template
    ) first_version
    WHERE first_version.subject_id=f.subject_id AND first_version.name=f.name AND first_version.pos=1
), f.created_by);

CREATE TABLE flow_template_grant (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    subject_id BIGINT NOT NULL,
    template_name VARCHAR(80) NOT NULL,
    username VARCHAR(64) NOT NULL,
    permission VARCHAR(16) NOT NULL CHECK (permission IN ('USE','EDIT')),
    granted_by VARCHAR(64) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uq_flow_template_grant (subject_id, template_name, username),
    FOREIGN KEY (subject_id) REFERENCES subject(id)
);
ALTER TABLE audit_event ADD COLUMN actor_name VARCHAR(80) NOT NULL DEFAULT '';
ALTER TABLE audit_event ADD COLUMN detail VARCHAR(500) NOT NULL DEFAULT '';
