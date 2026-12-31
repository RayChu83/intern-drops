CREATE EXTENSION IF NOT EXISTS vector;

ALTER TABLE jobs
    ADD COLUMN embedding_requested_at TIMESTAMPTZ,
    ADD COLUMN embedding vector(1024),
    ADD COLUMN embedding_model TEXT,
    ADD CONSTRAINT jobs_embedding_model_check CHECK ((embedding IS NULL) = (embedding_model IS NULL));

-- Jobs the worker already read came through the queue, so they need a vector too.
UPDATE jobs SET embedding_requested_at = enriched_at WHERE enriched_at IS NOT NULL;
