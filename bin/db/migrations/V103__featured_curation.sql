-- V103: the Featured curation config (one row, id 'front'). Idempotent, DDL only.
CREATE TABLE IF NOT EXISTS featured_curation (
    id          TEXT        PRIMARY KEY CHECK (id = 'front'),
    source      TEXT        NOT NULL,
    curated     JSONB       NOT NULL DEFAULT '[]',
    engagement  JSONB       NOT NULL DEFAULT '{}',
    updated_by  TEXT,
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
GRANT SELECT, INSERT, UPDATE ON featured_curation TO :app_user;
