-- V107: the ID token of the sign-in a remember-me record came from. A session restored from the record hands it to the
-- identity provider when the reader signs out; without it the provider asks them to confirm. It is no credential for the
-- wiki. Null for password and SAML sign-ins, and for records from before.
ALTER TABLE login_token ADD COLUMN IF NOT EXISTS sso_id_token TEXT;
