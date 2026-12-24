CREATE TABLE
    jobs (
        id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
        apply_url TEXT NOT NULL UNIQUE,
        company TEXT NOT NULL,
        title TEXT NOT NULL,
        category TEXT,
        locations TEXT[] NOT NULL DEFAULT '{}',
        sponsorship TEXT,
        terms TEXT[] NOT NULL DEFAULT '{}',
        posted_at TIMESTAMPTZ,
        first_seen_at TIMESTAMPTZ NOT NULL DEFAULT now(),
        queued_at TIMESTAMPTZ,
        source TEXT NOT NULL
    );