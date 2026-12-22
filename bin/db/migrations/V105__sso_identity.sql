-- V105: which account an identity provider's person belongs to (issuer + subject), for sign-in through a
-- broker such as Keycloak whose subject differs from the one stored in users.attributes (sso.subject).
-- link_subject is the account's sso.subject when the row was made: a row counts only while the two are equal,
-- so changing or clearing sso.subject (SCIM externalId) also ends the link made here.
CREATE TABLE IF NOT EXISTS sso_identity (
    issuer        TEXT         NOT NULL,
    subject       TEXT         NOT NULL,
    login_name    VARCHAR(100) NOT NULL REFERENCES users (login_name) ON UPDATE CASCADE ON DELETE CASCADE,
    link_subject  TEXT         NOT NULL,
    created       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (issuer, subject)
);
CREATE INDEX IF NOT EXISTS sso_identity_login_name ON sso_identity (login_name);
GRANT SELECT, INSERT, DELETE ON sso_identity TO :app_user;
