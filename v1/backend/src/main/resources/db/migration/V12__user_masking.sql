CREATE TABLE user_masking (
    owner_name VARBINARY(1024) PRIMARY KEY,
    encrypted_terms MEDIUMTEXT NOT NULL
);
