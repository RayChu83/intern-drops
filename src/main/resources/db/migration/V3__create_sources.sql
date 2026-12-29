CREATE TABLE
    sources (
        source TEXT PRIMARY KEY,
        first_loaded_at TIMESTAMPTZ NOT NULL DEFAULT now()
    );

INSERT INTO sources (source) SELECT DISTINCT source FROM jobs;
