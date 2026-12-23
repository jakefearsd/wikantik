-- V106: which provider session a remember-me record came from, so that a sign-out at the identity provider
-- (OpenID Connect Back-Channel Logout) deletes it. Null for password and SAML sign-ins, and for records from before.
-- sso_session is the ID token's sid, null when the provider names none.
ALTER TABLE login_token ADD COLUMN IF NOT EXISTS sso_issuer  TEXT;
ALTER TABLE login_token ADD COLUMN IF NOT EXISTS sso_session TEXT;
ALTER TABLE login_token ADD COLUMN IF NOT EXISTS sso_subject TEXT;
CREATE INDEX IF NOT EXISTS login_token_sso_session ON login_token (sso_session) WHERE sso_session IS NOT NULL;
CREATE INDEX IF NOT EXISTS login_token_sso_subject ON login_token (sso_subject) WHERE sso_subject IS NOT NULL;
