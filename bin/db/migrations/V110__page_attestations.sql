-- V110: attestations of page text (approved, built, withdrawn) and the current body state of each page,
-- for SimpleAgilityDesignApprovalApi (WIKIENG-15). Idempotent, DDL only.
--
-- Neither table has a foreign key to the page tables: deleting a page must not remove a record (DPA-23)
-- or the row that tells a caller the page is gone (DPA-24). Neither holds page text.
CREATE TABLE IF NOT EXISTS page_attestations (
    id              BIGSERIAL    PRIMARY KEY,
    kind            TEXT         NOT NULL CHECK (kind IN ('approved', 'built', 'withdrawn')),
    canonical_id    CHAR(26)     NOT NULL,
    slug            TEXT         NOT NULL,   -- the page's name when recorded
    version         INTEGER,                 -- where the text was found; NULL for withdrawn
    body_hash       TEXT,                    -- v1:<hex>; NULL for withdrawn
    withdraws       BIGINT       REFERENCES page_attestations (id),
    by_name         TEXT         NOT NULL,
    by_ref          TEXT,
    note            TEXT,
    acted_at        TIMESTAMPTZ  NOT NULL,
    recorded_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    source_product  TEXT         NOT NULL,
    source_item     TEXT,
    source_url      TEXT,
    key_owner       VARCHAR(100) NOT NULL,   -- owner of the key that wrote it, or the administrator
    idempotency_key TEXT         NOT NULL,
    request_hash    CHAR(64)     NOT NULL,   -- to tell a repeat from a conflict
    UNIQUE (key_owner, idempotency_key)
);
CREATE INDEX IF NOT EXISTS page_attestations_page_idx ON page_attestations (canonical_id, id DESC);
CREATE UNIQUE INDEX IF NOT EXISTS page_attestations_withdraws_idx ON page_attestations (withdraws)
    WHERE withdraws IS NOT NULL;
-- A record is never changed. The REVOKE is needed where the migrate role's default privileges
-- (bin/db/create-migrate-user.sh) already gave the application's role UPDATE on the new table.
GRANT SELECT, INSERT, DELETE ON page_attestations TO :app_user;
REVOKE UPDATE ON page_attestations FROM :app_user;
GRANT USAGE, SELECT ON SEQUENCE page_attestations_id_seq TO :app_user;

CREATE SEQUENCE IF NOT EXISTS page_body_state_seq;
CREATE TABLE IF NOT EXISTS page_body_state (
    canonical_id CHAR(26)    PRIMARY KEY,
    seq          BIGINT      NOT NULL UNIQUE,  -- next value of the sequence on every change; the cursor
    slug         TEXT        NOT NULL,
    version      INTEGER,
    body_hash    TEXT,
    changed_at   TIMESTAMPTZ NOT NULL,
    deleted      BOOLEAN     NOT NULL DEFAULT FALSE
);
GRANT SELECT, INSERT, UPDATE ON page_body_state TO :app_user;
GRANT USAGE, SELECT ON SEQUENCE page_body_state_seq TO :app_user;
