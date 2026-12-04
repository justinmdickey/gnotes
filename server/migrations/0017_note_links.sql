-- The [[wiki links]] each note holds, as the lowercased titles they point at, derived from its
-- text on each edit that changes them (links.rs), so a note can list what links to it.
-- Notes that predate this table are filled in once at startup.
CREATE TABLE note_links (
    note_id TEXT NOT NULL REFERENCES notes(id) ON DELETE CASCADE,
    -- The link's title, trimmed and lowercased; the part before a "|" alias.
    target  TEXT NOT NULL
);
CREATE INDEX note_links_target ON note_links(target);