ALTER TABLE jobs
    ADD COLUMN open BOOLEAN NOT NULL DEFAULT true;

CREATE INDEX jobs_newest_open ON jobs ((coalesce(posted_at, '-infinity')) DESC, id DESC) WHERE open;
