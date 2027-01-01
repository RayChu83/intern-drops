ALTER TABLE jobs
    ADD COLUMN embedding_attempts INT NOT NULL DEFAULT 0,
    ADD COLUMN embedding_retry_at TIMESTAMPTZ;
