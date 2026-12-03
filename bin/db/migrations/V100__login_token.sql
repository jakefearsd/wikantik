-- V100: remember-me records, shared by every app container on this database (blue/green stage B1).
CREATE TABLE IF NOT EXISTS login_token (
    token_hash  CHAR(64)    PRIMARY KEY,
    login_name  TEXT        NOT NULL,
    origin      TEXT        NOT NULL CHECK (origin IN ('password', 'sso')),
    created     TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires     TIMESTAMPTZ NOT NULL
);
CREATE INDEX IF NOT EXISTS login_token_login_name ON login_token (login_name);
CREATE INDEX IF NOT EXISTS login_token_expires ON login_token (expires);
GRANT SELECT, INSERT, DELETE ON login_token TO :app_user;
