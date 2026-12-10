-- Scoped keys: a new 'add' access level (create notes and append, never edit or delete), and an
-- optional notebook a key is limited to (with the notebooks inside it). SQLite can't change a CHECK,
-- so the table is rebuilt; existing keys keep their id, hash and scope and get no notebook limit.
-- `notebook_id` has no foreign key: a limited key whose notebook is later gone sees nothing, rather
-- than turning into an unlimited one.
CREATE TABLE api_keys_new (
    id           TEXT PRIMARY KEY,
    user_id      TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    name         TEXT NOT NULL,
    scope        TEXT NOT NULL CHECK (scope IN ('read', 'add', 'write')),
    token_hash   TEXT NOT NULL UNIQUE,
    created_at   INTEGER NOT NULL,
    last_used_at INTEGER,
    notebook_id  TEXT
);
INSERT INTO api_keys_new (id, user_id, name, scope, token_hash, created_at, last_used_at)
    SELECT id, user_id, name, scope, token_hash, created_at, last_used_at FROM api_keys;
DROP TABLE api_keys;
ALTER TABLE api_keys_new RENAME TO api_keys;
CREATE INDEX api_keys_user ON api_keys (user_id);

-- The name of the API key that made a history entry; NULL for a person's own edits. A copy, not a
-- reference, so the entry still says who wrote it after the key is revoked.
ALTER TABLE note_versions ADD COLUMN key_name TEXT;
