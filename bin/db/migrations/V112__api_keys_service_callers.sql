-- V112: a calling program's record takes a key's place in api_keys (SA-125, ICL-12).
--
-- Such a program brings an access token of the identity provider, not a key. Its row has the token's issuer and
-- subject instead of a key hash, and the same owner, scope, label and revocation as a key. label is the client's name.
-- One active row for each issuer and subject. Existing rows are not touched.
--
-- An older container lists such a row without a fingerprint and can revoke it; no bearer key ever matches it. Every row
-- it writes has a key_hash, so the check never refuses one. 2.9.20 is the first release that reads the scope mcp_agent,
-- which such a row may hold.
-- contract-since: 2.9.20
--
-- Idempotent: IF NOT EXISTS, drop-if-exists + re-add. Safe to re-run.

ALTER TABLE api_keys ADD COLUMN IF NOT EXISTS token_issuer  VARCHAR(300);
ALTER TABLE api_keys ADD COLUMN IF NOT EXISTS token_subject VARCHAR(255);
ALTER TABLE api_keys ALTER COLUMN key_hash DROP NOT NULL;

ALTER TABLE api_keys DROP CONSTRAINT IF EXISTS api_keys_credential_chk;
ALTER TABLE api_keys
    ADD CONSTRAINT api_keys_credential_chk CHECK (
        (key_hash IS NULL) = (token_subject IS NOT NULL)
        AND (token_issuer IS NULL) = (token_subject IS NULL));

CREATE UNIQUE INDEX IF NOT EXISTS api_keys_token_identity_idx
    ON api_keys (token_issuer, token_subject) WHERE revoked_at IS NULL AND token_subject IS NOT NULL;
