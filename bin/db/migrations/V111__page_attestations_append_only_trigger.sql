-- V111: page_attestations stays append-only where one role both owns the table and runs the wiki.
--
-- V110 took UPDATE on the records away from the application's role. The foreign-key check of
-- "withdraws" runs as the table's owner and locks the record it points at (SELECT ... FOR KEY SHARE),
-- which needs UPDATE. Where a separate migrate role owns the table that is fine. Where the
-- application's role owns it (a workstation, a small installation), the owner itself had lost UPDATE
-- and no withdrawal could be written: "permission denied for table page_attestations".
--
-- The rule moves into a trigger, which holds whoever owns the table, and the privilege goes back.
-- The trigger answers with the same error code a missing privilege gives (42501).

CREATE OR REPLACE FUNCTION page_attestations_refuse_update() RETURNS trigger LANGUAGE plpgsql AS $fn$
BEGIN
    RAISE EXCEPTION 'page_attestations is append-only: a record is never changed'
        USING ERRCODE = 'insufficient_privilege';
END
$fn$;

CREATE OR REPLACE TRIGGER page_attestations_no_update
    BEFORE UPDATE ON page_attestations
    FOR EACH STATEMENT EXECUTE FUNCTION page_attestations_refuse_update();

GRANT UPDATE ON page_attestations TO :app_user;
