ALTER TABLE jobs
    ADD COLUMN description TEXT,
    ADD COLUMN enriched_at TIMESTAMPTZ;
