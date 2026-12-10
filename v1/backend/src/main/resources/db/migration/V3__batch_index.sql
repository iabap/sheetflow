-- Existing batches retain their original UUID, artifact and immutable profile reference.
CREATE TABLE batch_sequence (
  subject_id BIGINT NOT NULL, business_day DATE NOT NULL, seq INT NOT NULL,
  PRIMARY KEY(subject_id,business_day), FOREIGN KEY(subject_id) REFERENCES subject(id)
);
ALTER TABLE batch ADD COLUMN eligible_count INT NULL, ADD COLUMN letter_count INT NULL,
  ADD COLUMN eligible_amount DECIMAL(38,2) NULL, ADD COLUMN mapping_json JSON NULL;
