-- The note's history: checkpoints of the doc's oplog frontiers at meaningful points in time
-- (rooms.rs), one per editing session, so a past version can be rebuilt and restored.
-- Notes from before this table have no checkpoints; their history starts with the first edit after.
CREATE TABLE note_versions (
    id         INTEGER PRIMARY KEY,
    note_id    TEXT NOT NULL REFERENCES notes(id) ON DELETE CASCADE,
    -- The doc's oplog frontiers at that point, as Loro encodes them.
    version    BLOB NOT NULL,
    user_id    TEXT,
    created_at INTEGER NOT NULL
);
CREATE INDEX note_versions_note ON note_versions(note_id, created_at);