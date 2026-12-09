-- Web Push: one row per browser that turned reminders on. `endpoint` is the push service's URL for it;
-- `p256dh` and `auth` are its keys (base64url), which each message is encrypted for.
CREATE TABLE push_subs (
    id         INTEGER PRIMARY KEY,
    user_id    TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    endpoint   TEXT NOT NULL UNIQUE,
    p256dh     TEXT NOT NULL,
    auth       TEXT NOT NULL,
    created_at INTEGER NOT NULL
);
CREATE INDEX push_subs_user ON push_subs(user_id);

-- Reminders (tasks.rs, reminders.rs): a time and a repeat after a task's due date.
ALTER TABLE note_tasks ADD COLUMN time TEXT;
ALTER TABLE note_tasks ADD COLUMN repeat TEXT;

-- Each person's time zone (IANA, e.g. America/Indiana/Indianapolis), sent by their app, since a
-- reminder's time is their wall time.
ALTER TABLE users ADD COLUMN tz TEXT;

-- Reminders already sent, so each fires once per person, across restarts and reindexing.
-- `at` is the task's date and time as written, `YYYY-MM-DD HH:MM`.
CREATE TABLE reminders_sent (
    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    note_id TEXT NOT NULL REFERENCES notes(id) ON DELETE CASCADE,
    text    TEXT NOT NULL,
    at      TEXT NOT NULL,
    sent_at INTEGER NOT NULL,
    PRIMARY KEY (user_id, note_id, text, at)
);

-- Snoozed reminders: sent again at `due_at` (ms since 1970), to that person only.
CREATE TABLE reminder_snoozes (
    id      INTEGER PRIMARY KEY,
    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    note_id TEXT NOT NULL REFERENCES notes(id) ON DELETE CASCADE,
    line    INTEGER NOT NULL,
    text    TEXT NOT NULL,
    due_at  INTEGER NOT NULL
);
CREATE INDEX reminder_snoozes_due ON reminder_snoozes(due_at);
