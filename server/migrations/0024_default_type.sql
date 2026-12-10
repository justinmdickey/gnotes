-- New notes in this notebook start with this type. No foreign key: a deleted type means no default.
ALTER TABLE notebooks ADD COLUMN default_type_id TEXT;
