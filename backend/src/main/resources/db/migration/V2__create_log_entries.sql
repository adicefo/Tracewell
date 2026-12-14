-- Log entries: the hot, append-heavy table.
-- bigserial instead of uuid: smaller rows and indexes, cheap sequential inserts,
-- and a stable tie-breaker for keyset pagination on equal timestamps.

CREATE TABLE log_entries (
    id              bigserial   PRIMARY KEY,
    project_id      uuid        NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    -- Event time as reported by the client.
    "timestamp"     timestamptz NOT NULL,
    -- Server time, so clock skew on clients can be spotted and retention has a trusted clock.
    received_at     timestamptz NOT NULL DEFAULT now(),
    -- Stored as text: readable in psql and in plain SQL filters, and the CHECK keeps the set closed.
    -- The extra bytes per row are negligible next to message and stack trace.
    level           text        NOT NULL CHECK (level IN ('TRACE', 'DEBUG', 'INFO', 'WARN', 'ERROR', 'FATAL')),
    service         text,
    logger          text,
    message         text        NOT NULL,
    exception_class text,
    stack_trace     text,
    properties      jsonb       NOT NULL DEFAULT '{}'::jsonb CHECK (jsonb_typeof(properties) = 'object'),
    -- Filled by error grouping (phase 7); NULL until then.
    fingerprint     text
);

-- Default explorer view (newest first within a project) and keyset pagination:
-- WHERE project_id = ? AND (timestamp, id) < (?, ?) ORDER BY timestamp DESC, id DESC.
-- Its leading project_id also serves the FK cascade on project delete.
CREATE INDEX ix_log_entries_project_time ON log_entries (project_id, "timestamp" DESC, id DESC);

-- Level filter ("only ERROR") stays an index range scan instead of filtering the whole project.
CREATE INDEX ix_log_entries_project_level_time ON log_entries (project_id, level, "timestamp" DESC);

-- Full-text search on message. The 'simple' config does no stemming or stop words, which suits
-- log text (identifiers, codes, mixed languages). Queries must use the same expression to hit it.
CREATE INDEX ix_log_entries_message_fts ON log_entries USING gin (to_tsvector('simple', message));

-- Custom property filter (prop=key:value) via containment: properties @> '{"key":"value"}'.
-- jsonb_path_ops is smaller and faster than the default opclass and only supports @>, which is all we need.
CREATE INDEX ix_log_entries_properties ON log_entries USING gin (properties jsonb_path_ops);
