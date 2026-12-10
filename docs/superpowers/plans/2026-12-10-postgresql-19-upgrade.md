# PostgreSQL 19 Upgrade Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Move production from PostgreSQL 18.7 to 19.0 by dump and restore onto a fresh volume. Rehearse the move, and
its rollback, on docker2 first.

**Architecture:**
- One release changes everything that names the version:
  - the test images;
  - the compose `db` image and its data volume (a new key, `pgdata19`);
  - the backup sidecar;
  - the restore drill;
  - two new commands, `bin/remote.sh pg-upgrade` and `bin/remote.sh pg-rollback`.
- Deploying that release changes nothing on the database, because blue/green deploys start only the app slots
  (`up -d --no-deps`).
- `pg-upgrade` then does the cutover in one locked run:
  1. move the sidecar to the 19 image;
  2. stop the app slots;
  3. take a backup and count every table;
  4. start `db` on 19 with the new volume;
  5. restore with the existing `restore.sh`;
  6. compare the counts;
  7. start the app slots.
- The PG 18 volume is never touched, which is what makes `pg-rollback` possible.

**Tech Stack:** bash (`bin/remote.sh`, `bin/backup/verify-restore.sh`, stub-driven `bin/tests/*.sh`), docker compose,
PostgreSQL 19.0, pgvector 0.8.7.

**Spec:** `docs/superpowers/specs/2026-12-10-postgresql-19-upgrade-evaluation.md`

## Global Constraints

- **Database image:** `pgvector/pgvector:0.8.7-pg19@sha256:89879f41d564f67b0c1462a491d16fcbc6de39ac10db17e7a4bba2138a5e0ba5`.
  - This tag has the same digest as `0.8.7-pg19-bookworm`, so it is the Debian 12 build and glibc collation is
    unchanged.
  - Use the short tag. `bin/docker-cleanup.sh` parses the major with `[:-]pg([0-9]+)</pgvector.image>`, so the tag
    must end in `-pgNN`.
- **pom `<pgvector.image>` and `PostgresTestDb`:** `pgvector/pgvector:0.8.7-pg19`, with no digest, as today.
- **Backup sidecar** (prod and cloud): `postgres:19.0-alpine@sha256:5486f5ec5895b1865a92723024e364ed90d09f3def5380251a0523df50608baa`.
  - That is the Hub manifest-list digest. Confirm it with `docker buildx imagetools inspect postgres:19.0-alpine`
    before committing.
- **pgvector stays 0.8.7.** Version 1.0.0 is out of scope.
- **Data volume key:** `pgdata19`, so the PG 18 volume `pgdata` survives as the rollback. Every later major bump renames
  it again (`pgdata<major>`).
- **The cutover runs on docker1 only with the owner present.** Rehearse on docker2 first, with the replica env, and
  never ship production's `.env` there.
- **Release version:** ask the owner for the exact string before cutting it.
- **Other repositories are read-only.** The database image is internal, so this needs no SA decision-log entry.
- **Repo rules:**
  - no empty catch blocks or swallowed errors;
  - stage files by name;
  - commit messages are 1–3 lines, ending `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.

## Review Focus

1. **Someone recreates `db` after the release deploys but before `pg-upgrade` runs** (a bare `up -d`, a host reboot
   with a recreate). PG 19 would then start on an empty `pgdata19`.
   - `pg-upgrade` must refuse when `pgdata19` already exists, and print which volume holds the data.
   - Test: `pg_upgrade_refuses_existing_target_volume` (Task 3).
2. **The pre-upgrade backup fails** (disk full, a `pg_dump` error).
   - Nothing on the database changes, the app slots are started again, and the run exits non-zero.
   - Test: `pg_upgrade_backup_failure_restarts_apps` (Task 3).
3. **Row counts differ after the restore.**
   - The app slots stay down, the run exits 1, and it prints the exact `pg-rollback` command.
   - Test: `pg_upgrade_count_mismatch_keeps_apps_down` (Task 3).
4. **Running it again after success.**
   - It reports "already on PostgreSQL 19" and exits 0, changing nothing.
   - Test: `pg_upgrade_noop_when_already_on_target` (Task 3).
5. **`pg-rollback` with no PG 18 volume, or a REF whose compose has no older major.**
   - It refuses with exit 2 before stopping anything.
   - Test: `pg_rollback_refuses_without_old_volume` (Task 4).

---

### Task 1: The restore drill fails on SQL errors

**Files:**
- Modify: `bin/backup/verify-restore.sh:88-91`
- Create: `bin/tests/test-verify-restore.sh`

**Interfaces:**
- Consumes: none.
- Produces: `verify-restore.sh` exits non-zero when the dump load hits any SQL error. The image default stays
  `VERIFY_PG_IMAGE:-…`; Task 2 changes its value.

- [ ] **Step 1: Write the failing test.**
  - `bin/tests/test-verify-restore.sh` follows `test-backup.sh`'s sandbox style.
  - It puts a stub `docker` on `PATH`, which emulates psql:
    - on `exec -i … psql …` with stdin containing the line `BROKEN STATEMENT;`, it exits 3 **only if** the
      arguments contain `ON_ERROR_STOP=1`, and otherwise exits 0, as real psql does;
    - `pg_isready` succeeds, and the `SELECT COUNT(*)` calls print `5`.
  - The snapshot directory has a gzipped `db.sql` holding `BROKEN STATEMENT;`, a `pages.tar.gz` with one `.md` file,
    and a matching `checksums.sha256`.
  - Cases:
    - `broken_dump_fails_the_drill`: exit status ≠ 0, and the output contains `failed to load`.
    - `clean_dump_passes`: a dump without the broken line exits 0 and prints `RESTORE VERIFICATION PASSED`.
- [ ] **Step 2: Run it and see the first case fail.**
  - Run `bash bin/tests/test-verify-restore.sh`.
  - Expected: FAIL `broken_dump_fails_the_drill`, because the drill passed.
- [ ] **Step 3: Fix the drill.**
  - Add `-v ON_ERROR_STOP=1` to the load's `psql` call (line 88).
  - On failure the drill prints the last 20 lines of the load log, which it already does.
- [ ] **Step 4: Run the test again.** Expected: both cases PASS.
- [ ] **Step 5: Commit.**
  ```bash
  git add bin/backup/verify-restore.sh bin/tests/test-verify-restore.sh
  git commit -m "fix(backup): restore drill stops on the first SQL error (a partly failed load passed)"
  ```

### Task 2: Pin PostgreSQL 19 everywhere, and guard the pins

**Files:**
- Create: `bin/tests/test-pg-image-pins.sh`
- Modify:
  - `pom.xml:61`
  - `wikantik-jdbc/src/test/java/com/wikantik/jdbc/testing/PostgresTestDb.java:181`
  - `docker-compose.yml:2-20,65` (the image comment, the image, the volume mount, the volume declaration)
  - `docker-compose.prod.yml:94-95`, and the comment at `:132`
  - `docker-compose.cloud.yml:236`, and the comments at `:63,:165`
  - `bin/backup/verify-restore.sh:29`

**Interfaces:**
- Consumes: Task 1's drill.
- Produces: the pins in Global Constraints, and the compose volume key `pgdata19`. Task 3 reads that volume key from
  `docker compose config`.

- [ ] **Step 1: Write the pin test `bin/tests/test-pg-image-pins.sh`.**
  - It reads `T` from the pom `<pgvector.image>`, which must match `^pgvector/pgvector:[0-9.]+-pg([0-9]+)$`, and takes
    the major `M` from it.
  - It asserts each of these, with a failure message naming the file:
    - `docker-compose.yml` `db` image is `T@sha256:<64 hex>`;
    - `PostgresTestDb.java` contains `"T"`;
    - `verify-restore.sh` contains `VERIFY_PG_IMAGE:-T}`;
    - the backup images in `docker-compose.prod.yml` and `docker-compose.cloud.yml` match
      `^postgres:M\.[0-9]+-alpine@sha256:[0-9a-f]{64}$`;
    - `docker-compose.yml` mounts `pgdataM:/var/lib/postgresql` and declares `pgdataM:` under `volumes:`.
  - Parse with grep and sed; no yq.
- [ ] **Step 2: Run it.**
  - Run `bash bin/tests/test-pg-image-pins.sh`.
  - Expected: FAIL only on the volume rule (`pgdata` lacks the major), which shows the test reads the current files
    correctly.
- [ ] **Step 3: Change every pin to the values in Global Constraints.**
  - Rename the volume `pgdata` to `pgdata19`, in the mount and in the declaration.
  - Rewrite the `db` comment:
    - this is PostgreSQL 19.0, the Debian 12 build;
    - a major bump is a dump and restore onto a new `pgdata<major>` volume using `bin/remote.sh pg-upgrade`, never
      an image swap;
    - the old volume is the rollback.
  - Update the sidecar comments that say `postgres:18`.
- [ ] **Step 4: Run the related suites.**
  - Run `bash bin/tests/test-pg-image-pins.sh && bash bin/tests/test-docker-cleanup.sh && bash bin/tests/test-compat-check.sh && bash bin/tests/test-remote.sh`.
  - Expected: all PASS. If a suite asserts the literal `pgdata` or `pg18`, update its expectation.
- [ ] **Step 5: Commit.**
  ```bash
  git add bin/tests/test-pg-image-pins.sh pom.xml docker-compose.yml docker-compose.prod.yml docker-compose.cloud.yml \
      bin/backup/verify-restore.sh wikantik-jdbc/src/test/java/com/wikantik/jdbc/testing/PostgresTestDb.java
  git commit -m "build: PostgreSQL 19.0 (pgvector 0.8.7-pg19, Debian 12) for tests, compose, sidecar and drill; data volume pgdata19"
  ```

### Task 3: `bin/remote.sh pg-upgrade`

**Files:**
- Modify:
  - `bin/remote.sh`: a new `cmd_pg_upgrade`, the dispatch line next to `restore)`, and the header usage list.
  - `bin/tests/test-remote.sh`: add `pg-upgrade` and `pg-rollback` to the help loop at `:207`.
- Create: `bin/tests/test-remote-pg-upgrade.sh`, which uses the same `FAKE_ENV` sandbox helpers as `test-remote.sh`.
  Source or copy its setup.

**Interfaces:**
- Consumes:
  - `cmd_restore`'s pieces: `_acquire_deploy_lock`, `_remote_topology`, `_remote_container`, `_remote_bluegreen
    reset-lease` and `_retag_latest_to_active`.
  - The compose `db` volume key from Task 2.
- Produces:
  - `_start_apps_after_restore TOPOLOGY`, extracted from the end of `cmd_restore`; `cmd_restore` calls it unchanged.
  - A remote state file `${REMOTE_REPO_DIR}/.pg-upgrade-state`, with lines `old_image=…`, `old_volume=…`,
    `new_volume=…`, `snapshot=/backups/daily/<date>` and `finished=<UTC ISO>`. Task 4 reads it.

`bin/remote.sh [--dry-run] pg-upgrade` runs these steps, in order. Each step prints `pg-upgrade N/9: …`.

1. **Preflight; change nothing, exit 2 on refusal.**
   - Read the target image and volume from `docker compose … config --format json` (`services.db.image`, and the
     `services.db.volumes` entry whose target is `/var/lib/postgresql`).
   - Read the running server's major from `SHOW server_version_num`.
   - Target major equal to the running major: print `already on PostgreSQL M` and exit 0.
   - Target major lower than the running major: refuse.
   - The target volume `<project>_<key>` already exists: refuse, naming the volume the running `db` uses.
   - Free space on the docker root is less than 3 × `pg_database_size`: refuse.
2. **Take the deploy lock.**
3. **Move the backup sidecar to the 19 image.**
   - `docker rm -f` the sidecar, then `up -d --no-deps backup`. Blue/green refuses `--force-recreate`.
   - Assert `pg_dump --version` reports major M.
4. **Stop the app slots,** exactly as `cmd_restore` does.
5. **Back up.**
   - `_remote_container backup daily`, then read `/backups/daily/LATEST` and check `sha256sum -c`.
   - This replaces today's 02:00 daily snapshot with a newer one. The NAS still holds the 02:00 copy.
   - If this fails: start the app slots again (`_start_apps_after_restore`) and exit 1.
6. **Count every table.**
   - Exact `count(*)` for every ordinary and partitioned table in `public`, run in the old server, saved to
     `/backups/pg-upgrade/<date>-before.txt` as `table count` lines sorted by name.
   - The query is `query_to_xml(format('select count(*) as n from %I.%I', …))`.
7. **Start the new server.**
   - Write the state file.
   - `rm -s -f db`, then `up -d --no-deps db`.
   - Wait up to 120 s for `healthy`.
   - Assert that the server major is M.
8. **Restore.**
   - `_remote_container restore /backups/daily/<date>`.
   - Count again into `…-after.txt`.
   - `diff` the before and after files.
   - Check that `select count(*) from pg_index where not indisvalid` is 0, and that `vector` is installed.
   - On any failure: leave the app slots down, print `bin/remote.sh pg-rollback <REF>` with the state file's values,
     and exit 1.
9. **Start the app slots.**
   - Call `_start_apps_after_restore`.
   - Append `finished=` to the state file.
   - Print the volume kept for rollback.

- [ ] **Step 1: Write the failing tests** in `test-remote-pg-upgrade.sh`, driving `--dry-run` traces, and the ssh stub
  where it must answer. If the stub can't fail a command on demand, add `FAKE_SSH_FAIL_ON=<regex>` (exit 1 when the
  remote command matches) and `FAKE_SSH_REPLY_<n>`-style canned outputs.
  - `pg_upgrade_steps_in_order`: the trace shows, in order, sidecar recreate, app `rm -s -f`, `backup daily`,
    `rm -s -f db`, `up -d --no-deps db`, `restore /backups/daily/`, `reset-lease` (blue/green), then `up -d
    --no-recreate`.
  - `pg_upgrade_takes_deploy_lock`.
  - `pg_upgrade_noop_when_already_on_target`: the stub reports `190000` as the server version. Exit 0, the output
    contains `already on PostgreSQL 19`, and the trace has no `rm`.
  - `pg_upgrade_refuses_older_target`: the server reports `200000`. Exit 2.
  - `pg_upgrade_refuses_existing_target_volume`: `docker volume inspect repo_pgdata19` succeeds. Exit 2, the output
    names `repo_pgdata19`, and the trace has no `rm`.
  - `pg_upgrade_backup_failure_restarts_apps`: `FAKE_SSH_FAIL_ON='backup daily'`. Exit 1, the trace has no `rm -s -f
    db`, and the apps were started again.
  - `pg_upgrade_count_mismatch_keeps_apps_down`: the after-counts differ. Exit 1, the output contains `pg-rollback`,
    and there is no app `up` after the restore.
  - `restore_unchanged_after_refactor`: the existing `test-remote.sh` restore cases pass unmodified.
- [ ] **Step 2: Run them.** `bash bin/tests/test-remote-pg-upgrade.sh`. Expected: FAIL (an unknown command).
- [ ] **Step 3: Implement `cmd_pg_upgrade` and `_start_apps_after_restore` as specified above,** with help text in the
  `_subcommand_help` style.
- [ ] **Step 4: Run the tests.**
  - Run `bash bin/tests/test-remote-pg-upgrade.sh && bash bin/tests/test-remote.sh && shellcheck bin/remote.sh`.
  - Expected: all PASS, and shellcheck clean.
- [ ] **Step 5: Commit.**
  ```bash
  git add bin/remote.sh bin/tests/test-remote.sh bin/tests/test-remote-pg-upgrade.sh
  git commit -m "feat(ops): remote.sh pg-upgrade: dump/restore cutover to a new PostgreSQL major on a fresh volume, counts compared"
  ```

### Task 4: `bin/remote.sh pg-rollback REF`

**Files:**
- Modify: `bin/remote.sh`, `bin/tests/test-remote-pg-upgrade.sh`

**Interfaces:**
- Consumes: Task 3's state file and `_start_apps_after_restore`.
- Produces: the rollback command that the runbook (Task 5) and the rehearsal (Task 7) run.

`bin/remote.sh [--dry-run] pg-rollback REF` puts the database back on the volume and image it ran on before
`pg-upgrade`. REF is a git ref, such as `v2.9.12^` or `v2.9.11`, whose `docker-compose.yml` names the old image and
volume.

1. **Preflight; exit 2 on refusal.**
   - REF's `docker-compose.yml` (`git show REF:docker-compose.yml`) has a `db` image whose `-pgNN` major is lower than
     the current file's.
   - The state file exists, and its `old_volume` exists on the remote.
2. **Take the deploy lock.**
3. **Stop the app slots,** then `rm -s -f db`.
4. **Ship REF's `docker-compose.yml`** to `REMOTE_REPO_DIR`. Back up the current file first, as
   `docker-compose.yml.pg-upgrade`.
5. **Start the old server.** `up -d --no-deps db`, wait for healthy, and assert the server major is the old one.
6. **Start the app slots** with `_start_apps_after_restore`.
7. **Print a warning.** The text says:
   - writes made since the cutover are not in this database;
   - revert the pin commit before the next deploy, or the next deploy ships the new compose again;
   - the new volume is left in place.

- [ ] **Step 1: Write the failing tests.**
  - `pg_rollback_steps_in_order`: the trace shows app `rm -s -f`, `rm -s -f db`, the compose file shipped, `up -d
    --no-deps db`, then the apps started.
  - `pg_rollback_refuses_without_old_volume`: `docker volume inspect` of `old_volume` fails. Exit 2, and the trace has
    no `rm`.
  - `pg_rollback_refuses_ref_without_older_major`: REF is `HEAD`. Exit 2.
  - `pg_rollback_requires_ref`: no argument. Exit 2, and the output contains `missing REF`.
- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement `cmd_pg_rollback`.**
- [ ] **Step 4: Run the tests.** `bash bin/tests/test-remote-pg-upgrade.sh && shellcheck bin/remote.sh`. Expected:
  PASS.
- [ ] **Step 5: Commit** with message `feat(ops): remote.sh pg-rollback REF: back to the previous PostgreSQL volume and image`.

### Task 5: Docs and runbook

**Files:**
- Modify:
  - `docs/admin/WikantikOperations.md`: a new §1.27 "Major PostgreSQL upgrade", and the line at `:1238`.
  - `docs/admin/DockerDeployment.md:56-58,361-366,474,478`
  - `docs/admin/BackupAndRecovery.md:22,487-497`
  - `docs/admin/CloudDeployment.md:118,122`
  - `docs/admin/GettingStartedGuide.md:51,292`
  - `docs/developer/Testing.md:12`, `docs/developer/Building.md:12`
  - `wikantik-it-tests/README.md:4`
  - `docker/db/001-init.sql:10`
  - `CHANGELOG.md` `[Unreleased]`

**Interfaces:**
- Consumes: the command names and flags from Tasks 3 and 4.
- Produces: the runbook that Tasks 7 and 8 follow.

- [ ] **Step 1: Write WikantikOperations §1.27,** covering:
  - when a major bump applies;
  - the sequence: release, rehearse on a replica, cutover with `pg-upgrade`;
  - what each step does and where the counts land;
  - the expected downtime (from the Task 7 measurement; fill it in then);
  - rollback with `pg-rollback REF`, and that writes made since the cutover are lost by it;
  - removing the old volume after 7 days;
  - pgvector minor and major updates being separate (`ALTER EXTENSION vector UPDATE`).
  Point DockerDeployment's "not a plain image swap" line to it.
- [ ] **Step 2: Bring the other docs up to date.**
  - Replace pg18, 18.7 and `postgres:18` mentions with the 19 values.
  - Leave historical statements (CHANGELOG history, the dependency-log past entries) as they are.
- [ ] **Step 3: Add the CHANGELOG entry and a `docs/developer/dependency-upgrade-log.md` entry.**
  - PostgreSQL 19.0, published 2026-11-19, so it passes the two-week rule.
  - The sidecar is 19.0-alpine.
  - pgvector is held at 0.8.7.
- [ ] **Step 4: Check the docs.**
  - Run `bash bin/tests/test-check-md-links.sh` and `mvn -q -pl wikantik-main test -Dtest=ConfigSurfaceDriftTest`.
    The second is a smoke check; no config keys change.
  - Expected: PASS.
- [ ] **Step 5: Commit** with message `docs: PostgreSQL 19 pins and the major-upgrade runbook (WikantikOperations 1.27)`.

### Task 6: Gate and release

- [ ] **Step 1: Run the release gate.**
  - Run `bin/agent-build.sh start pg19 -- bin/run-tests.sh --all`, polling `bin/agent-build.sh wait pg19 540` until
    it reports SUCCESS.
  - Expected: every line PASS.
  - Confirm that the IT containers ran `pgvector/pgvector:0.8.7-pg19` (`docker ps` during the IT phase).
- [ ] **Step 2: Ask the owner for the exact version string.** 2.9.12 is likely.
- [ ] **Step 3: Cut, push and watch the release.** Use the usual chain: park the untracked files, `printf 'n\n' |
  bin/cut-release.sh X.Y.Z`, `git push origin main vX.Y.Z`, `gh run watch`, then restore the untracked files.
  **Do not deploy to docker1 yet.**

### Task 7: Rehearse on docker2 (replica)

docker2 also runs the backoffice and jakemon stacks. Touch only the `repo` compose project, `~/wikantik/pages` and
`~/wikantik/backups`.

- [ ] **Step 1: The owner refreshes the replica env.** Give them this `!` command:
  `bin/replica-env.sh --base-url http://docker2:8080/ --embedder-url http://docker2:11434 .env.prod .env.replica`
- [ ] **Step 2: Clear the stale December stack on docker2.**
  - Run `ssh docker2 'cd ~/wikantik/repo && docker compose -f docker-compose.yml -f docker-compose.prod.yml down -v'`.
    This removes `repo_pgdata` and `repo_backup-unused-pgdata`, which are stale copies from 2026-12-08.
  - Empty `~/wikantik/pages` and `~/wikantik/backups`.
  - Check with `docker volume ls | grep repo_`: expect nothing.
- [ ] **Step 3: Build a PG 18 baseline the way production is today.**
  - `git worktree add <scratchpad>/wt-2911 v2.9.11`.
  - From that worktree, run `bin/dr-restore.sh docker2 --env-file <repo>/.env.replica --image-tag 2.9.11
    --snapshot-host docker1 --snapshot-path /data/wikantik/backups/daily`.
  - Then `REMOTE_ENV_FILE=remote-docker2.env bin/remote.sh topology bluegreen`.
  - Check that `select version()` reports 18.7, and that `bin/smoke-wiki.sh http://docker2:8080` is OK.
- [ ] **Step 4: Deploy the new release to the replica.**
  - Run `REMOTE_ENV_FILE=remote-docker2.env bin/deploy-release.sh X.Y.Z` from the main checkout.
  - Check that `db` is still 18.7 with its container unchanged (the same container ID as before), and that the slot
    runs X.Y.Z. This proves the release deploy leaves the database alone.
- [ ] **Step 5: Run the upgrade on the replica.**
  - Run `time REMOTE_ENV_FILE=remote-docker2.env bin/remote.sh pg-upgrade`.
  - Expected: exit 0, the counts match, the server is 19.0, and `repo_pgdata` is kept.
  - Record the wall time and the time the apps were down.
- [ ] **Step 6: Verify the replica.**
  - `bin/smoke-wiki.sh http://docker2:8080` reports SMOKE OK.
  - `/api/health` is UP, and `/api/capabilities` answers.
  - A search bundle shows `topSimilarity` > 0, so hybrid search works and is not BM25-only.
  - Sign in with a drill account made with psql, edit a page and save it.
  - `bin/remote.sh status` shows the active slot.
- [ ] **Step 7: Rehearse the rollback.**
  - Run `REMOTE_ENV_FILE=remote-docker2.env bin/remote.sh pg-rollback v2.9.11`.
  - Expected: the server is 18.7 and the smoke test is OK.
- [ ] **Step 8: Run the upgrade a second time.**
  - Remove `repo_pgdata19` on docker2, restore the shipped compose (`docker-compose.yml.pg-upgrade` back into place,
    or redeploy), then run `pg-upgrade` again.
  - Expected: success. This proves the path can be repeated after a rollback.
- [ ] **Step 9: Fill in and commit the runbook.**
  - Write the measured downtime into §1.27, and fix anything the rehearsal showed. A defect found here means
    returning to Task 3 or 4 with a failing test first.
  - Run `bin/backup/verify-restore.sh` on the replica's new snapshot.
  - Commit the runbook timing.
- [ ] **Step 10: Tear down the replica.**
  - Run `ssh docker2 'cd ~/wikantik/repo && docker compose -f docker-compose.yml -f docker-compose.prod.yml -f docker-compose.bluegreen.yml down -v'`.
  - Run `git worktree remove` for the v2.9.11 worktree.

### Task 8: Production cutover (owner at the dashboard)

- [ ] **Step 1: Pre-checks.**
  - `ssh docker1 'cat /home/jakefear/wikantik/repo/.env' | cmp -s - .env.prod`.
  - The NAS pulled last night's backup.
  - `bin/remote.sh status` is healthy.
- [ ] **Step 2: Deploy the release.**
  - Run `bin/deploy-release.sh X.Y.Z`.
  - Verify the usual checks (health, slot labels, smoke), and that `db` is still 18.7.
  - Run the next step in the same sitting. Review Focus 1 is the risk between the two.
- [ ] **Step 3: Run the upgrade.**
  - Run `time bin/remote.sh pg-upgrade`.
  - Expected: exit 0 and matching counts.
- [ ] **Step 4: Verify production.**
  - Health is UP.
  - Slot image labels are correct.
  - `bin/smoke-wiki.sh http://docker1:8080` is OK.
  - `/sso/login` returns a 302 to Google.
  - A search bundle shows `topSimilarity` > 0.
  - The owner signs in and makes an edit.
  - The jakemon dashboard shows the DB exporter and backup gauges reporting. This is read-only: if they don't report,
    tell the owner, and change nothing in jakemon.
- [ ] **Step 5: Back up and drill.**
  - Run `bin/remote.sh backup-trigger`.
  - Run `bin/backup/verify-restore.sh` on a copy of the new snapshot (Task 1's strict drill, 19 image).
- [ ] **Step 6: Wrap up.**
  - File the field report.
  - Update the `project_docker1_prod_deployment` memory: PG 19 on `repo_pgdata19`, and when `repo_pgdata` may be
    removed.
  - Write `WikantikOperations` §1.27's production timing.

### Task 9: After the cutover

- [ ] **Step 1: Update the prod wiki pages.**
  - These are the pages that state the PG version, listed in the spec's inventory: DockerDeployment, WikantikOnDocker,
    DevelopingWithPostgresql, WikantikDevelopment and the others.
  - Edit them through the admin MCP. Production is authoritative: edit the live text, don't push repo copies.
- [ ] **Step 2: Remove the old volume after at least 7 days.**
  - Give the owner a `!` command: `ssh docker1 'docker volume rm repo_pgdata'`.
  - Then delete `.pg-upgrade-state` and `docker-compose.yml.pg-upgrade` on docker1.
