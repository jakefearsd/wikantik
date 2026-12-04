-- V101: the active-writer lease for lease mode (blue/green stage C). One row per lease name; expand-only.
CREATE TABLE IF NOT EXISTS ha_lease (
    name                    TEXT        PRIMARY KEY,
    holder                  TEXT,
    epoch                   BIGINT      NOT NULL DEFAULT 0,
    expires                 TIMESTAMPTZ NOT NULL DEFAULT now(),
    renewed                 TIMESTAMPTZ NOT NULL DEFAULT now(),
    released                BOOLEAN     NOT NULL DEFAULT false,
    holder_version          TEXT,
    last_takeover           TIMESTAMPTZ,
    takeover_kind           TEXT        CHECK (takeover_kind IN ('planned', 'unplanned')),
    last_unplanned_takeover TIMESTAMPTZ,
    hold                    BOOLEAN     NOT NULL DEFAULT false
);
INSERT INTO ha_lease (name) VALUES ('active') ON CONFLICT DO NOTHING;
GRANT SELECT, UPDATE ON ha_lease TO :app_user;
