-- V109: api_keys.scope admits 'attest', the scope of a calling product that records design approvals. No other scope
-- satisfies it, 'all' included. Only an administrator can issue one. Existing rows are not touched.
--
-- 2.9.20 is the first release that reads a scope it does not know as one that matches nothing, so an older
-- container on this schema refuses such a key instead of failing on it.
-- contract-since: 2.9.20
--
-- Idempotent: drop-if-exists + re-add. Safe to re-run.

ALTER TABLE api_keys DROP CONSTRAINT IF EXISTS api_keys_scope_chk;
ALTER TABLE api_keys
    ADD CONSTRAINT api_keys_scope_chk CHECK (scope IN ('mcp', 'mcp_admin', 'mcp_agent', 'mcp_read', 'tools', 'all', 'attest'));
