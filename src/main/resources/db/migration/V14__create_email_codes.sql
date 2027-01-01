CREATE TABLE email_codes (
    id UUID PRIMARY KEY,
    email TEXT NOT NULL CHECK (email = lower(email)),
    code_hash BYTEA NOT NULL,
    tries INTEGER NOT NULL DEFAULT 0,
    used BOOLEAN NOT NULL DEFAULT false,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE edit_passes (
    token_hash BYTEA PRIMARY KEY,
    email TEXT NOT NULL CHECK (email = lower(email)),
    expires_at TIMESTAMPTZ NOT NULL
);
