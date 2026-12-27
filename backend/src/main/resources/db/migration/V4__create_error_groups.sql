-- Error grouping: ERROR and FATAL entries get a fingerprint at ingestion (log_entries.fingerprint), and every
-- distinct fingerprint of a project is one row here. The batch writer upserts these rows in the same
-- transaction that inserts the entries, so the counts never include entries that were not written.
-- Entries written before this migration keep a NULL fingerprint and are not grouped.

CREATE TABLE error_groups (
    id               uuid        PRIMARY KEY DEFAULT uuidv7(),
    project_id       uuid        NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    -- Hex SHA-256 of the normalized exception class and top stack frames (or of the normalized message).
    fingerprint      text        NOT NULL CHECK (fingerprint ~ '^[0-9a-f]{64}$'),
    -- Taken from the first occurrence. It is derived from the same normalized input as the fingerprint,
    -- so every occurrence of the group would produce the same title.
    title            text        NOT NULL CHECK (length(title) BETWEEN 1 AND 300),
    -- Event time (the client's "timestamp"), like the log explorer shows.
    first_seen       timestamptz NOT NULL,
    last_seen        timestamptz NOT NULL,
    -- Every occurrence since the group was created. Retention deletes old entries but does not lower it.
    occurrence_count bigint      NOT NULL CHECK (occurrence_count > 0),
    -- One group per fingerprint and project; the upsert (ON CONFLICT) relies on it. The leading project_id
    -- also serves the FK cascade on project delete.
    CONSTRAINT uq_error_groups_project_fingerprint UNIQUE (project_id, fingerprint),
    CONSTRAINT ck_error_groups_seen_order CHECK (first_seen <= last_seen)
);

-- Group list, most recently seen first, with keyset pagination on (last_seen, id).
CREATE INDEX ix_error_groups_project_last_seen ON error_groups (project_id, last_seen DESC, id DESC);

-- Drill-down: the entries of one group, newest first, with the explorer's keyset pagination. Also lets retention
-- check cheaply whether a group still has entries. Partial, because most entries (INFO, DEBUG, ...) have no
-- fingerprint and would only make the index bigger.
CREATE INDEX ix_log_entries_project_fingerprint_time ON log_entries (project_id, fingerprint, "timestamp" DESC, id DESC)
    WHERE fingerprint IS NOT NULL;
