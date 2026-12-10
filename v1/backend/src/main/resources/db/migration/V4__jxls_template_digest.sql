-- Integrity of the exact workbook approved for new JXLS profile versions.
-- Existing snapshots remain unchanged and need no backfill.
ALTER TABLE profile_version ADD COLUMN template_sha256 CHAR(64) CHARACTER SET ascii NULL;
