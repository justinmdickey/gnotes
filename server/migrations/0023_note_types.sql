-- Note types: a person's named lists of properties. A note uses its owner's types.
-- Deleting sets deleted_at; the row stays so old values keep their names.
CREATE TABLE note_types (
    id         TEXT PRIMARY KEY,
    owner_id   TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    name       TEXT NOT NULL,
    icon       TEXT NOT NULL DEFAULT 'note',
    -- JSON array of property objects, in display order; removed ones stay with "removed": true.
    properties TEXT NOT NULL DEFAULT '[]',
    position   INTEGER NOT NULL,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    deleted_at INTEGER
);
CREATE INDEX note_types_owner ON note_types(owner_id);
CREATE UNIQUE INDEX note_types_name ON note_types(owner_id, name COLLATE NOCASE) WHERE deleted_at IS NULL;

-- The "type" key of the note's props map, as written; may name a type that is gone.
ALTER TABLE notes ADD COLUMN type_id TEXT;
CREATE INDEX notes_type ON notes(type_id);

-- Each note's property values, derived from its props map on every edit that changes them
-- (props.rs). The doc stays the only source; this is an index for lists, views and relations.
CREATE TABLE note_props (
    note_id    TEXT NOT NULL REFERENCES notes(id) ON DELETE CASCADE,
    prop_id    TEXT NOT NULL,
    -- 0 for a single value; the position in a list value.
    ord        INTEGER NOT NULL DEFAULT 0,
    text_value TEXT,
    num_value  REAL,
    PRIMARY KEY (note_id, prop_id, ord)
);
CREATE INDEX note_props_text ON note_props(prop_id, text_value);
CREATE INDEX note_props_num ON note_props(prop_id, num_value);
CREATE INDEX note_props_target ON note_props(text_value);
