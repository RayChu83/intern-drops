CREATE TABLE users (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    email TEXT NOT NULL UNIQUE CHECK (email = lower(email)),
    paused BOOLEAN NOT NULL DEFAULT false,
    instant_alerts BOOLEAN NOT NULL DEFAULT false,
    taste vector(1024)
);

CREATE TABLE preferences (
    user_id BIGINT PRIMARY KEY REFERENCES users ON DELETE CASCADE,
    categories TEXT[] NOT NULL DEFAULT '{}',
    areas TEXT[] NOT NULL DEFAULT '{}',
    terms TEXT[] NOT NULL DEFAULT '{}',
    degrees TEXT[] NOT NULL DEFAULT '{}',
    company_sizes TEXT[] NOT NULL DEFAULT '{}',
    short_note TEXT,
    graduation_date DATE CHECK (extract(day FROM graduation_date) = 1)
);
