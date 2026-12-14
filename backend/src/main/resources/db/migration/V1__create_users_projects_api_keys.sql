-- Accounts, projects and API keys.
-- uuidv7() (PostgreSQL 18) gives time-ordered ids, so new rows append to the end of the
-- primary key index instead of landing at random pages like uuid v4 would.

CREATE TABLE users (
    id            uuid        PRIMARY KEY DEFAULT uuidv7(),
    -- The application lowercases emails before saving; the CHECK makes a forgotten
    -- normalization fail loudly instead of allowing two accounts that differ only in case.
    email         text        NOT NULL,
    password_hash text        NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT uq_users_email UNIQUE (email),
    CONSTRAINT ck_users_email_lowercase CHECK (email = lower(email))
);

CREATE TABLE projects (
    id         uuid        PRIMARY KEY DEFAULT uuidv7(),
    owner_id   uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    name       text        NOT NULL CHECK (length(name) BETWEEN 1 AND 100),
    created_at timestamptz NOT NULL DEFAULT now()
);

-- Every project query is "projects of the current user"; also backs the FK for cascades.
CREATE INDEX ix_projects_owner_id ON projects (owner_id);

CREATE TABLE api_keys (
    id           uuid        PRIMARY KEY DEFAULT uuidv7(),
    project_id   uuid        NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    name         text        NOT NULL CHECK (length(name) BETWEEN 1 AND 100),
    key_prefix   text        NOT NULL,
    -- Hex-encoded SHA-256 of the full key. The raw key is never stored.
    key_hash     text        NOT NULL CHECK (key_hash ~ '^[0-9a-f]{64}$'),
    created_at   timestamptz NOT NULL DEFAULT now(),
    last_used_at timestamptz,
    revoked_at   timestamptz,
    -- Ingestion looks a key up by its prefix on every request; unique so the lookup
    -- returns at most one row and the hash comparison is a single check.
    CONSTRAINT uq_api_keys_key_prefix UNIQUE (key_prefix)
);

-- Key list per project in the UI; also backs the FK for cascades.
CREATE INDEX ix_api_keys_project_id ON api_keys (project_id);
