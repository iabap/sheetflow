CREATE TABLE api_token (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    owner_by VARCHAR(128) NOT NULL,
    display_name VARCHAR(80) NOT NULL DEFAULT '',
    name VARCHAR(80) NOT NULL,
    token_prefix VARCHAR(16) NOT NULL,
    token_hash CHAR(64) NOT NULL UNIQUE,
    authorities_json TEXT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    last_used_at TIMESTAMP(6) NULL,
    expires_at TIMESTAMP(6) NULL,
    revoked BOOLEAN NOT NULL DEFAULT FALSE,
    INDEX ix_api_token_owner (owner_by, revoked)
);
