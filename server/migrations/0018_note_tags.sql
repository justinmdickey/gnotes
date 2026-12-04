-- The #tags each note holds, as the lowercased words after its "#", derived from its text on each
-- edit that changes them (tags.rs), so a Tags page can list every tag with its notes.
-- Notes that predate this table are filled in once at startup.
CREATE TABLE note_tags (
    note_id TEXT NOT NULL REFERENCES notes(id) ON DELETE CASCADE,
    -- The tag's word, lowercased: a letter, then letters, digits, "_" "-" or "/".
    tag     TEXT NOT NULL
);
CREATE INDEX note_tags_tag ON note_tags(tag);