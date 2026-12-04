-- A pinned note sits at the top of every list it appears in.
-- Set by its editors, for everyone who sees the note.
ALTER TABLE notes ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0;