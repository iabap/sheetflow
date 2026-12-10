-- Append-only M1: keep previous profile versions, report snapshots and ZIP keys intact.
ALTER TABLE subject ADD COLUMN active BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE profile_version
    ADD COLUMN template_mode VARCHAR(16) NOT NULL DEFAULT 'LEGACY',
    ADD COLUMN anchors_json JSON NULL,
    ADD COLUMN rules_json JSON NULL;
ALTER TABLE batch
    ADD COLUMN business_no VARCHAR(80) NULL,
    ADD COLUMN remark VARCHAR(240) NULL,
    ADD COLUMN created_by VARCHAR(255) NULL,
    ADD UNIQUE KEY uq_batch_business_no (business_no);
