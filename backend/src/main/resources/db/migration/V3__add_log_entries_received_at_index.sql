-- Retention deletes by received_at (the server's clock, so a client with a wrong clock can neither keep
-- entries forever nor have them deleted early): DELETE ... WHERE received_at < now() - <days>.
-- BRIN instead of B-tree: rows are appended in received_at order, so per-block min/max summaries find the
-- old blocks just as well, at a tiny fraction of the size and with almost no cost on the hot insert path.
CREATE INDEX ix_log_entries_received_at ON log_entries USING brin (received_at);
