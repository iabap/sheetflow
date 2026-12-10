CREATE TABLE subject (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE
);

CREATE TABLE profile_version (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    subject_id BIGINT NOT NULL,
    version_no INT NOT NULL,
    subject_name VARCHAR(100) NOT NULL,
    title VARCHAR(120) NOT NULL,
    address VARCHAR(240) NOT NULL,
    contact VARCHAR(120) NOT NULL,
    accounts VARCHAR(900) NOT NULL,
    columns_json JSON NOT NULL,
    logo_key VARCHAR(100),
    template_key VARCHAR(100),
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uq_subject_profile_version (subject_id, version_no),
    FOREIGN KEY (subject_id) REFERENCES subject(id)
);

CREATE TABLE batch (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    profile_id BIGINT NOT NULL,
    cutoff DATE NOT NULL,
    status VARCHAR(16) NOT NULL,
    ar_sha256 CHAR(64) CHARACTER SET ascii NOT NULL,
    ledger_sha256 CHAR(64) CHARACTER SET ascii NOT NULL,
    report_json JSON NOT NULL,
    artifact_key VARCHAR(100),
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    FOREIGN KEY (profile_id) REFERENCES profile_version(id),
    INDEX ix_batch_profile_created (profile_id, created_at)
);

CREATE TABLE audit_event (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    actor VARCHAR(255) NOT NULL,
    subject_code VARCHAR(32),
    action_code VARCHAR(32) NOT NULL,
    object_id VARCHAR(80),
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    INDEX ix_audit_subject_created (subject_code, created_at)
);

INSERT INTO subject (code) VALUES ('DEMO');
INSERT INTO profile_version (subject_id,version_no,subject_name,title,address,contact,accounts,columns_json)
SELECT id,1,'示例设备公司（合成）','应收往来询证函','','','1122010020,2204010020',JSON_OBJECT()
FROM subject WHERE code='DEMO';
