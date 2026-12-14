CREATE TABLE app_user (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    username VARCHAR(64) NOT NULL UNIQUE,
    display_name VARCHAR(80) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    role VARCHAR(16) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    password_managed BOOLEAN NOT NULL DEFAULT FALSE,
    created_by VARCHAR(64) NOT NULL DEFAULT 'system',
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
);

CREATE TABLE ai_model_config (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(80) NOT NULL,
    provider VARCHAR(24) NOT NULL,
    base_url VARCHAR(512) NOT NULL,
    model_name VARCHAR(128) NOT NULL,
    api_key VARCHAR(512),
    is_default BOOLEAN NOT NULL DEFAULT FALSE,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_by VARCHAR(64) NOT NULL DEFAULT 'system',
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
);
INSERT INTO ai_model_config(name,provider,base_url,model_name,is_default)
VALUES ('本机 Ollama · Qwen 3.6','OLLAMA','http://127.0.0.1:11434','qwen3.6:35b-mlx',TRUE);

CREATE TABLE serial_rule (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    code VARCHAR(40) NOT NULL UNIQUE,
    name VARCHAR(80) NOT NULL,
    prefix VARCHAR(40) NOT NULL DEFAULT '',
    date_format VARCHAR(16) NOT NULL DEFAULT 'YYYY',
    `separator` VARCHAR(8) NOT NULL DEFAULT '-',
    range_start BIGINT NOT NULL DEFAULT 1,
    range_end BIGINT NOT NULL DEFAULT 9999,
    current_value BIGINT NOT NULL DEFAULT 0,
    pad_width INT NOT NULL DEFAULT 4,
    reset_cycle VARCHAR(16) NOT NULL DEFAULT 'YEARLY',
    last_period VARCHAR(16) NOT NULL DEFAULT '',
    created_by VARCHAR(64) NOT NULL DEFAULT 'system',
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
);
INSERT INTO serial_rule(code,name,prefix) VALUES ('LETTER_NO','询证函发函编号','KDJD');

ALTER TABLE flow_template ADD COLUMN visibility VARCHAR(16) NOT NULL DEFAULT 'SHARED';
ALTER TABLE flow_template ADD COLUMN description VARCHAR(400) NOT NULL DEFAULT '';
UPDATE flow_template SET created_by='trial' WHERE created_by='local:trial';

CREATE TABLE flow_run (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    subject_code VARCHAR(32) NOT NULL,
    template_id BIGINT NULL,
    template_name VARCHAR(80) NOT NULL,
    template_revision INT NOT NULL DEFAULT 0,
    run_mode VARCHAR(16) NOT NULL,
    created_by VARCHAR(64) NOT NULL,
    created_by_name VARCHAR(80) NOT NULL,
    source_files_json JSON NOT NULL,
    output_filename VARCHAR(255) NOT NULL,
    output_type VARCHAR(16) NOT NULL,
    file_count INT NOT NULL,
    row_count INT NOT NULL,
    serial_rule_code VARCHAR(40),
    serial_range VARCHAR(160),
    artifact_key VARCHAR(120) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    INDEX ix_flow_run_user_time (created_by, created_at),
    INDEX ix_flow_run_time (created_at)
);
