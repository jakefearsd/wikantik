# Wikantik Database Migrations

This directory holds the canonical, ordered schema definition for the
Wikantik PostgreSQL database. Every schema change ships as a numbered,
idempotent migration so production databases can be brought forward
safely and repeatably.

## Files

The earliest, foundational migrations (illustrative, not the full list — see
this directory for the current set):

- `V001__schema_migrations.sql` — tracking table used by `migrate.sh`
- `V002__core_users_groups.sql` — users, roles, groups, group_members + default admin seed
- `V003__policy_grants.sql` — database-backed authorization policy
- `V004__knowledge_graph.sql` — knowledge graph tables + pgvector + embeddings
- `V005__hub_membership.sql` — Hub centroids and Hub membership proposals
- `V006__hub_discovery_proposals.sql` — cluster-based hub discovery review queue
- `V007__hub_discovery_proposal_status.sql` — dismissed-status tracking for V006

Data backfills are **not** versioned migrations — they live as one-off
scripts in `bin/db/one-shots/` (SQL or shell, dated or descriptively named),
run by hand against the target database, never through `migrate.sh`.

The companion scripts live one directory up (`bin/db/`):

- `../migrate.sh` — apply any pending migrations to an existing database.
  Runs are serialised by a PostgreSQL advisory lock (`hashtext('wikantik.migrate')`),
  so two containers starting together apply each migration once; a runner that
  cannot get the lock within `MIGRATE_LOCK_TIMEOUT` seconds (default 300) fails.
  A migration and its `schema_migrations` row commit in one transaction.
  `--check` (exit 3 when something is pending) and `--pending` change nothing
- `../install-fresh.sh` — create a new DB + app user and run `migrate.sh`
- `../create-migrate-user.sh` — provision the dedicated `migrate` PostgreSQL role

## Naming convention

```
V<NNN>__<snake_case_description>.sql
```

- `NNN` is a monotonically increasing zero-padded integer (`V006`, `V007`, …).
- Descriptions are lowercase snake_case.
- Double underscore separates the version from the description.
- One migration = one logical change. Don't bundle unrelated schema work.

## Rules for writing a migration

1. **Must be idempotent.** Use `CREATE TABLE IF NOT EXISTS`,
   `CREATE INDEX IF NOT EXISTS`, `ALTER TABLE … ADD COLUMN IF NOT EXISTS`,
   `INSERT … ON CONFLICT DO NOTHING`, and `INSERT … WHERE NOT EXISTS`.
   Running the same migration twice against the same database must be a
   no-op.
2. **Must not reference hard-coded role names** for grants. Use the
   `:app_user` psql variable — `migrate.sh` sets it from the
   `DB_APP_USER` environment variable (default `wikantik`).
3. **Must not be edited after it has been applied in production.** Once
   `V00N` has run anywhere other than local dev, fix mistakes by writing
   a follow-up `V00(N+1)` migration. The `schema_migrations` table
   assumes history is append-only.
4. **Keep migrations fast and focused.** Long-running data backfills
   should happen in application code with a progress indicator, not in
   a DDL migration that holds locks.
5. **Document prerequisites** at the top of the file, especially when
   the migration depends on a PostgreSQL extension or an earlier
   migration.

## Adding a new migration

1. Pick the next version number by looking at the highest `V*.sql` in
   this directory and incrementing.
2. Create `V<NNN>__<description>.sql`.
3. Write the DDL using the idempotent patterns above.
4. Run `../migrate.sh` against your local dev database to verify it
   applies cleanly.
5. Run `../migrate.sh` a second time to verify it is a no-op.
6. Commit the migration in the same commit as the code that depends on
   the schema change.

## Running migrations

```bash
# Against the default local dev database
bin/db/migrate.sh

# Check what has been applied
bin/db/migrate.sh --status

# Production: set connection vars and run
DB_NAME=wikantik_prod PGHOST=db.example.com PGUSER=migrate \
    PGPASSWORD='…' bin/db/migrate.sh
```

## The migrations are the only schema definition

The legacy `postgresql*.ddl` snapshot files were retired on 2026-08-22. Nothing else
defines the schema: `migrate.sh` applies this directory to real databases, and the
test fixture `com.wikantik.jdbc.testing.PostgresTestDb` (wikantik-jdbc test-jar) applies
the same files to a throwaway container, so a test that needs a table is a reason to
write the migration first — never a hand-written `CREATE TABLE` in a test
(`wikantik-war` `TestSchemaSingleSourceTest` enforces this).
