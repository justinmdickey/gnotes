-- The notebook Today uses; NULL means the default, a top-level notebook named "Daily".
ALTER TABLE users ADD COLUMN daily_notebook_id TEXT REFERENCES notebooks(id) ON DELETE SET NULL;
