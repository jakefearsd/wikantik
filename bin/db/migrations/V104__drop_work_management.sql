-- V104: drop the work management feature's database objects (the feature moved to the separate product
-- WikantikWork, SA-61) and take 'work' back out of the api_keys.scope constraint.
--
-- contract-since: 2.9.19
-- With wikantik.work.enabled=false (production's value) 2.9.19 issues no SQL against work_* (WorkWiring.build
-- returns null), but its API-key screens can still offer the 'work' scope until both blue/green slots run the
-- new version. The tightening ships now all the same: a 'work' key requested on the old slot during that
-- overlap is refused by the constraint, which is accepted (the feature is off and only the owner mints keys).
--
-- BEFORE applying, the owner removes the retired keys in a psql block (data, so deliberately not part of this
-- DDL-only migration):
--
--     DELETE FROM api_keys WHERE scope = 'work';
--
-- Order matters. The constraint is tightened FIRST: if an api_keys row with scope 'work' survives, the ADD
-- CONSTRAINT fails loudly and, because migrate.sh runs the file in one transaction (psql --single-transaction),
-- nothing has been dropped and the schema is exactly as it was.
--
-- Inventory (all created by V074-V092, V094-V096, V099): 33 tables, their 93 indexes, 20 identity sequences,
-- every constraint and every grant. No function, trigger, type, view or inserted row exists; no table outside
-- the feature has a foreign key into it. (V098 agent_report is a different feature: only its words overlap.)
-- The 33 tables are dropped in ONE statement, which PostgreSQL orders by their foreign keys, so no CASCADE is
-- needed and nothing outside the list can be reached. Indexes, identity sequences, constraints and grants go
-- with their tables. Idempotent: DROP TABLE IF EXISTS, and drop-if-exists + re-add of the constraint (V061 form).

-- The release applies migrations while the old slot still serves. ADD CONSTRAINT takes ACCESS EXCLUSIVE on
-- api_keys, so behind a long reader (pg_dump) every key-authenticated request would queue: give up after 10 s
-- instead (the transaction rolls back and migrate.sh stops). SET LOCAL lasts for this file's transaction only;
-- migrate.sh's own "SET lock_timeout = 0" is on its separate lock session and does not touch it.
SET LOCAL lock_timeout = '10s';

-- Drop and re-add in ONE statement, so no moment exists without the constraint.
ALTER TABLE api_keys
    DROP CONSTRAINT IF EXISTS api_keys_scope_chk,
    ADD CONSTRAINT api_keys_scope_chk CHECK (scope IN ('mcp', 'mcp_admin', 'mcp_read', 'tools', 'all'));

DROP TABLE IF EXISTS
    work_agent,
    work_agent_credential,
    work_agent_queue,
    work_agent_sponsor_history,
    work_attachment,
    work_attachment_blob,
    work_change,
    work_codehost_head,
    work_codehost_identity,
    work_codehost_lifecycle,
    work_comment,
    work_deployment,
    work_deployment_event,
    work_deployment_item,
    work_event,
    work_item,
    work_item_revision,
    work_link,
    work_member,
    work_mention,
    work_notification,
    work_notify_cursor,
    work_notify_pref,
    work_notify_skipped,
    work_product,
    work_product_event,
    work_product_hook,
    work_project,
    work_queue,
    work_saved_filter,
    work_sprint,
    work_watch,
    work_webhook;
