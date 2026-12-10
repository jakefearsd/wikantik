# PostgreSQL 19 upgrade: evaluation

Date: 2026-12-10. Asked by the owner: "evaluate upgrading PostgreSQL to version 19.0 as the next upgrade step. I expect
storage changes, so a full backup and restore is almost certainly required."

## Verdict

Go, as a dump-and-restore onto a fresh volume, keeping the PG 18 volume untouched as the rollback. Every check below
passed on real production data and on the full test gate. The expected downtime is about five minutes.

## What is being upgraded

| | Now (prod, docker1) | Target |
|---|---|---|
| Server | PostgreSQL 18.7 (Debian 12, `pgvector/pgvector:0.8.7-pg18`) | PostgreSQL 19.0 (Debian 12, `pgvector/pgvector:0.8.7-pg19-bookworm`) |
| pgvector | 0.8.7 | 0.8.7, unchanged |
| Backup sidecar (`pg_dump`) | `postgres:18.7-alpine` | `postgres:19.0-alpine` |
| JDBC driver | pgjdbc 42.7.15 | unchanged |

- PostgreSQL 19.0 was released 2026-11-19 (21 days ago); the `0.8.7-pg19` images on 2026-11-20. Both meet the
  two-week rule.
- pgvector 1.0.0 (2026-12-08) is a separate, later step: it is two days old, and it changes defaults (iterative HNSW
  scans on, IVFFlat probes). Moving only the server major keeps one variable at a time.
- Staying on the Debian 12 (bookworm) build keeps glibc collation identical. A dump and restore rebuilds every index
  anyway, so a later move to trixie is harmless but not needed now.

## Why a dump and restore

The on-disk format changes with every major version: the release notes require `pg_dumpall`, `pg_upgrade` or logical
replication. For a 702 MB database:

- **Dump and restore (chosen).** It uses the backup path we already run nightly and the restore we drill. A fresh
  volume leaves the PG 18 volume intact, so rollback is "point the db service back at it".
- **`pg_upgrade --link`.** It would need an image holding both server versions plus pgvector built for each, and it
  writes into the old cluster's files. It saves about a minute on a database this size. Rejected.
- **Logical replication.** It gives near-zero downtime at the cost of a second running cluster and a switchover
  procedure we have never run. A five-minute window doesn't justify it. Rejected.

## Evidence (2026-12-10)

**Production facts (read-only queries):**
- PG 18.7; the database is 702 MB; extensions are `vector 0.8.7`, `pgcrypto 1.4` and `plpgsql`.
- 352 indexes, one of them HNSW (over 26,401 embeddings) and none IVFFlat.
- Locale `en_US.utf8`, libc provider.

**Restore rehearsal:** last night's production backup (`daily/2026-12-10`, a 266 MB gzipped dump) was loaded into
throwaway containers, with `ON_ERROR_STOP=1`.

| | PG 18.7 | PG 19.0 |
|---|---|---|
| Load time | 38 s | 22 s |
| SQL errors | none | none |
| Invalid indexes | 0 | 0 |
| Row counts, all 117 tables | baseline | identical |
| HNSW index serves an ordered vector query | yes | yes |

`bin/backup/verify-restore.sh` also passes on both images (37 s and 29 s).

**Full test gate on PG 19:** `bin/run-tests.sh --parallel 4` passed with the test database image temporarily set to
`0.8.7-pg19-bookworm`, then reverted. That covers the unit reactor (every migration V001–V102 applied to an empty PG
19), the migration contract suite, the static checks and the IT phase (129 tests in the last module summary; all
modules green).

## The PG 19 incompatibilities, checked against this schema and configuration

From the official release notes, section "Migration to Version 19":

| Change | Affects us? |
|---|---|
| `standard_conforming_strings` always on; old dumps made with it off won't load | No: prod has it on, and the rehearsal loaded our pg_dump 18 output cleanly |
| btree_gist inet/cidr opclasses block `pg_upgrade` | No: btree_gist is not installed |
| Full-text search and `pg_trgm` classify characters by the locale provider | No: no tsvector, FTS or pg_trgm anywhere (search is Lucene plus pgvector) |
| `json_array()` over zero rows returns `[]`, not NULL | No: not used |
| `max_locks_per_transaction` default 64 → 128, lock sizing changed | No: we use the default |
| `io_workers` removed; JIT off by default | No: neither is set (JIT was on, but our queries are OLTP) |
| MD5 password warning; RADIUS removed | No: `password_encryption=scram-sha-256`, no MD5 role passwords, no RADIUS |
| CR/LF in role, database or tablespace names rejected | No |
| MULE_INTERNAL encoding removed | No: UTF8 |
| Parallel vacuum shares the cost limit | Harmless at our size |

Our own constructs that a major upgrade could touch were all exercised by the gate and the rehearsal:
- `xid8` and `pg_current_xact_id()` (work outbox cursors);
- declarative `audit_log` partitions, including runtime `CREATE TABLE … PARTITION OF`;
- identity columns, the advisory lock in `migrate.sh`, `gen_random_uuid()`, HNSW `vector_cosine_ops`;
- `GuardedDataSource`'s reliance on `ParameterStatus`.

No Java code reads the server version.

## Work to do

### 1. Repository changes (one release, no production effect on its own)
- `pom.xml` `pgvector.image` becomes `pgvector/pgvector:0.8.7-pg19-bookworm`.
- `PostgresTestDb` stops hard-coding the image and reads it from the pom (a surefire system property), so there is
  one pin for tests.
- `bin/backup/verify-restore.sh`:
  - its default image becomes the pg19 one;
  - **fix: load the dump with `ON_ERROR_STOP=1` and keep the load log on failure.** Today a dump that hits SQL errors
    still "passes" if the three counted tables have rows. Found during this evaluation.
- `docker-compose.yml` `db` image: `pgvector/pgvector:0.8.7-pg19-bookworm@sha256:…`, and the data volume renamed
  (e.g. `pgdata19`). The rename is what makes the old volume the rollback.
- Backup sidecar `postgres:19.0-alpine@sha256:…` in `docker-compose.prod.yml` and `docker-compose.cloud.yml`. A newer
  `pg_dump` dumps older servers, so the sidecar can go first.
- Docs that name the version: DockerDeployment, BackupAndRecovery, WikantikOperations, CloudDeployment, Testing,
  Building, wikantik-it-tests README and the wiki pages listed in the inventory. Also a new runbook section, "Major
  PostgreSQL upgrade" (there was none for 17 → 18).
- The SA decision log is untouched: the database image is internal to Wikantik and no other product reads it.

### 2. Production cutover, owner present (about 5 minutes of downtime)
1. **Rehearse first** with `bin/dr-restore.sh` on a non-prod host, using the new compose files. docker2 still holds
   stale `repo_*` volumes from its December stint, which must be cleared or isolated first.
2. Deploy the PG 19 backup sidecar (recreate the sidecar only), take a backup with it, and pull that backup off-box.
3. Put the site in maintenance and stop both app slots, so nothing writes.
4. Take the final dump with the PG 19 `pg_dump`, and check its checksum.
5. Stop `db`. Start `db` on the PG 19 image and the new volume. Restore with `docker/backup/restore.sh`.
6. Check the row counts against the dump (the rehearsal's comparison script), `invalid indexes = 0` and
   `select version()`.
7. Start the app slots and verify: health, `/api/capabilities`, `bin/smoke-wiki.sh`, a hybrid-search query that shows
   a real `topSimilarity`, sign-in, and an edit.
8. Keep the PG 18 volume for at least a week, then remove it by hand.

**Rollback** at any point before writes resume: point `db` back at the PG 18 image and the old volume. After writes
resume, rollback means a PG 19 dump restored into PG 18. `pg_dump` output is forward-compatible only, so treat that as
a restore of the last good backup.

## Decisions (owner, 2026-12-10)
- **Go on 19.0**, not 19.1.
- **Rehearse on docker2,** as a replica (`.env.replica`, `remote-docker2.env`).
- **When:** to be set. The cutover needs the owner at the dashboard.

## Refinements made while planning
Plan: `docs/superpowers/plans/2026-12-10-postgresql-19-upgrade.md`.

- **Image tag:** `0.8.7-pg19`, not `0.8.7-pg19-bookworm`.
  - Both have the same digest, so this is the Debian 12 build.
  - `bin/docker-cleanup.sh` parses the major from a tag that ends in `-pgNN`, so the short tag keeps it working.
- **`PostgresTestDb` keeps its literal image.** It does not read a surefire property, which would break IDE runs and
  modules that override surefire's configuration. A new `bin/tests/test-pg-image-pins.sh` checks that it, the pom,
  compose, the sidecars and the drill all agree.
- **The cutover is one command.** `bin/remote.sh pg-upgrade` does it, and `bin/remote.sh pg-rollback REF` reverses it,
  so the docker2 rehearsal runs exactly what production runs.
