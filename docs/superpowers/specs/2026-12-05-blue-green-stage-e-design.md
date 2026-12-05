# Blue/green stage E: rehearse on docker2, activate on docker1

Status: designed and approved by the owner 2026-12-05 ("I approve the design"). Release R is a minor release, 2.9.0
(owner: "a minor version release"; the exact string is confirmed before the cut). Earlier stages: `2026-12-02-blue-green-stages-a-b-design.md`
(A in 2.8.14, B in 2.8.16), `2026-12-03-blue-green-stage-c-design.md` (C in 2.8.17) and
`2026-12-04-blue-green-stage-d-design.md` (D and the reboot hardening, on main, unreleased). Their decisions stay in
force and are not restated.

## Intent

Turn blue/green on in production (docker1), after proving on real hardware with production data that every failure
mode behaves as designed. The owner's words:

- "Wait to activate it until we have stage E ready to deploy" (stage D), and the clustering stays optional.
- "You may leverage docker2 for testing and development, and to isolate disruptive drills, but the final deployment
  will be on docker1. You can fully replicate docker1 there as you see fit."
- A superuser rebooting the host is "a common use case I want to make sure is covered".
- "Get it done ASAP", with aggressive concurrency and capable models.

## Goals

- **G1.** docker1 runs the blue/green topology in production, on a release that contains stage D and the reboot
  hardening.
- **G2.** Evidence, from a replica of docker1 on docker2, that each failure mode behaves as designed: a release, a
  rollback, a killed active, a frozen active, a database restart, the hold, a whole-stack restart, and a real host
  reboot.
- **G3.** The numbers that only real hardware gives are measured, and any parameter they contradict is changed: boot
  to first lease read, crash takeover against the proxy's 30 s hold, the Docker daemon's shutdown behaviour, clock
  sync at boot.
- **G4.** All of it is repeatable: a drill runner and a host probe anyone can run again, and production procedures in
  the operations doc (first activation, the first release under blue/green, going back to single).

## Non-goals

- More than one host, database high availability, Tomcat clustering, automatic rollback.
- Wiring the docker2 replica into jakemon alerting: it would page the owner for a test box. The drill runner checks
  each slot's metrics directly instead.
- Changing the stage C/D designs, except where a drill proves them wrong (then the fix goes through the normal gate).

## Anti-goals (a failure even if everything "works")

- Any moment on docker1 with two writers.
- A lost page edit on docker1.
- A docker1 outage of more than a few minutes, or any disruptive drill on docker1 the owner did not choose to run.
- The replica on docker2 doing anything visible outside docker2: mail, single sign-on round trips, search-engine
  pings, connector fetches, analytics.
- Disturbing docker2's other tenants (jakemon central, backoffice, the test embedder) other than by a reboot the owner
  runs.

## Constraints

- docker1 writes other than the release and its deploy are commands the owner runs (`!`), per CLAUDE.md. The agent
  cuts, pushes, deploys and verifies the release itself.
- docker2 is the agent's to use, but it hosts jakemon central (Prometheus, Alertmanager, Grafana, Loki), backoffice
  (Umami, listmonk) and the GPU embedder the test gate uses. Touch only the Wikantik replica's own containers. A host
  reboot or daemon restart of docker2 is run by the owner.
- Deploying jakemon (central rules on docker2, the agent on docker1) changes production monitoring: the owner runs it.
- The release version string comes from the owner.
- The full gate is green before every commit; secrets and `.env*`/`remote.env` files are never read or printed by
  agents; home-lab addresses stay off the public wiki.
- A new `SA-<n>` entry only if something binds another repository (SA-38/SA-39 already cover the HA telemetry).

## Approaches (owner picked the first)

1. **Rehearse on a docker2 replica, then activate docker1 with gentle drills (picked).** Every disruptive drill,
   including a real host reboot, runs on the replica. docker1 gets the release, the switch, and only a rollback, a
   release and the hold, plus one killed active if the owner chooses.
2. **docker1 only.** Switch and run the full set in a quiet window. Fastest, but about 30 s outages per drill and a
   reboot that also takes pressroom and the embedder down.
3. **Activate without drills, watch alerts.** Rejected: the parked stage D items depend on numbers nobody has
   measured.

## Design

### E1. A docker1 replica on docker2

- Replace the November prod-clone stack on docker2 (compose project `repo`, still running) with a fresh replica
  restored from the latest NAS snapshot by `bin/dr-restore.sh docker2`. The image is the one docker1 would run (a
  local build of main until the release exists, then the release image).
- A second `remote.env`-shaped file (`remote-docker2.env`, gitignored like `remote.env`) so `bin/remote.sh`,
  `bin/container.sh` and `bin/bluegreen.sh` drive docker2 exactly as they drive docker1 (`REMOTE_ENV_FILE`).
- **A replica overlay** (an env/properties layer applied only on docker2) switches off every outbound side effect:
  outgoing mail, single sign-on, IndexNow and search-engine pings, connector syncs, the analytics relay, and anything
  else in `ini/wikantik.properties` that calls out. The embedder points at docker2's own. The builder lists every
  outbound integration found and how each is disabled; anything that cannot be disabled is a stop-and-ask.
- The replica then goes to `topology bluegreen` with the same scripts docker1 will use.

### E2. Host probe: `bin/bluegreen-probe.sh`

Read-only. Run against a host env file, it prints and saves a report:

- Docker version, the daemon's `shutdown-timeout` and `live-restore`, systemd's `TimeoutStopSec` for docker;
- the stack's restart policies and stop grace periods, as Docker sees them;
- clock sync state (`timedatectl`), and whether the clock was synced at the last boot if the logs show it;
- the time from container start to its first lease read (from the app log), the topology marker, free disk and memory;
- a pass/warn line for each fact the design depends on.

The owner runs it on docker1 (`!`); the agent runs it on docker2.

### E3. Drill runner: `bin/bluegreen-drill.sh`

- Driven by a host env file, like `remote.sh`. Runs named drills, each with preconditions (blue/green topology, one
  active, one standby, hold clear), an action, measurements, and pass criteria. Writes an evidence folder and a
  markdown summary per run.
- Measurements, while every drill runs: a reader through the proxy every 0.5 s (failures, longest latency, status
  codes), which slot is active and at which epoch, the lease row, and each slot's `/metrics` HA series. A writer probe
  (a scratch page saved every 2 s by a drill account) measures the write pause; it runs only with `--writes`, and the
  runner refuses `--writes` against a host env whose host is docker1's.
- Disruptive drills (kill, pause, dbrestart, stackrestart) run only with `--disruptive`.

| Drill | Action | Pass |
|---|---|---|
| release | `bluegreen.sh release` to a second image | no failed read; write pause ≤ 12 s (was 10 s; raised after the drills: the 2 s drain readiness grace that stops refused saves costs about 1.5 s of held requests); the new version active; the old one the warm spare |
| rollback | `bluegreen.sh rollback` | the same, back to the old version |
| kill | SIGKILL the active JVM | the spare active within lease + poll + 10 s; failed reads counted against the proxy's 30 s hold; the killed slot back as standby |
| pause | `docker pause` the active for 2 × lease, then unpause | the spare takes over after a lease; the unpaused one exits with code 3 and returns as standby; never two writers |
| dbrestart | restart the db container | no failover (same holder, same epoch); reads recover within 30 s of the database answering |
| hold | set the hold, kill the active, wait 2 × lease, `clear-hold` | no takeover while held; takeover within a poll + 20 s of the clear (tightened after the first drill: the standby now tracks the lease window during the hold) |
| stackrestart | stop-all/start-all, then kill-all/start-all twice | the last active version back each time; `last_unplanned_takeover` unchanged |
| reboot | the owner reboots the host; the runner's `--after-reboot` checks against state it saved before | the last active version back; time from boot recorded |

- Two lease-capable images with different versions are needed for the release drill and the reboot preference. The
  builder makes the second one from the same tree with only the version changed: a throwaway build, never pushed.

### E4. Parameters from the measurements

- The proxy's `lb_try_duration` (60 s since Task 4; it was 30 s) must exceed the worst measured kill takeover on the replica plus 5 s, or it is
  raised. The same check against the docker1 probe's boot-to-first-read.
- `BootPreference.YOUNG` (5 min) must exceed the measured boot-to-first-read by a wide margin.
- Each change goes through the normal gate, with a test.

### E5. Activation on docker1, in order

1. The owner runs the probe on docker1; the agent reviews it (clock sync, Docker settings, disk).
2. The agent cuts release R (the owner's version string), waits for the image, deploys it to docker1 in single mode
   (`bin/deploy-release.sh`), and verifies health, `/api/capabilities` and `bin/smoke-wiki.sh`.
3. The agent repeats the release and rollback drills on the replica with image R.
4. The owner deploys jakemon: central rules (docker2) and the agent (docker1).
5. The owner takes a backup and runs `bin/remote.sh topology bluegreen`.
6. Verification: `bluegreen.sh status`, reads through the proxy, both slots' series in Prometheus, no HA alert firing.
7. The owner runs the gentle drills on docker1 (rollback, release to the same image, hold set and cleared), and the
   kill drill only if they choose.
8. Going back at any time: `bin/remote.sh topology single`.

### E6. Records

- Operations doc §1.26: production activation, the first release under blue/green, going back to single, the drill
  runner and probe.
- This spec gets an appendix with the drill evidence (numbers only).
- The wiki: `BlueGreenReleasesDesign` stage E row and status, a short evidence summary without host addresses.
- Memory and a field report.

## Decisions after the builder check (controller's calls unless marked; the owner may correct)

- **Proxy hold, not a shorter lease.** A SIGKILLed holder never releases, so a crash takeover takes about 25-45 s
  (expiry 20-30 s after the kill, a poll, promotion), longer than `lb_try_duration` 30 s. Raise the proxy hold to 60 s
  (E4 still checks it against the measured worst case plus 5 s). A request waits longer during a crash but succeeds;
  the lease keeps its margin against long GC pauses.
- **The replica's .env.** `remote.sh deploy`/`bootstrap` copy the local `.env.prod` to the remote `.env`, and agents
  may not read `.env.prod`. A filter script (`bin/replica-env.sh`, run by the owner with `!`) writes the replica's env
  file from `.env.prod`: secrets regenerated or dropped, every outbound key switched off, everything else (dense
  backend, JVM sizing, embedding settings) kept. `remote.sh` gets a per-host local env-file setting (default: today's
  `.env.prod`), so driving docker2 never ships docker1's file.
- **The overlay goes in before the first boot.** Connector sources, work webhooks and notification mail live in the
  restored database too, so the replica boots with `wikantik.connectors.enabled=false` and work notify/webhooks off
  from its first start. The entrypoint gets a narrow, default-off switch that appends a properties block (tested;
  docker1 unchanged). dr-restore's app start waits for it.
- **docker2's monitoring.** docker2's agent does not scrape Wikantik slots (only docker1's `apps.alloy` has that rule),
  so the replica cannot raise HA alerts. Its backup gauges go to a scratch textfile folder. Its container logs reach
  Loki labelled with docker2, as the November clone's did.
- **The embedder.** The replica uses docker2's embedder with the production model, and must not start a full
  re-embed on it (the gate uses it); the builder checks the model name and the boot path.
- **Boot-to-first-lease-read on docker1** cannot be measured before activation (single mode holds no lease): the
  probe uses boot-to-health then, and runs again after activation.
- **docker1's reboot.** A pass/warn probe on docker1 is enough to activate: since the stack-restart rule the reboot
  path no longer depends on Docker's shutdown timing. A real docker1 reboot is optional, in a window the owner picks.
  The owner runs docker2's real reboot when the runner is ready for it.
- **The drill account** is a local admin created on the replica with psql; the scratch page has a fixed name.
- **The second image** is built from the same tree with the Dockerfile's `WIKANTIK_VERSION` build argument; the
  kill drill sends SIGKILL to the JVM from the host PID namespace, as the e2e does.

## What is left to the builder

- How the runner shares helpers with `bin/e2e/bluegreen-e2e.sh` (the e2e stays as it is).
- How the replica overlay is applied (env, properties file, compose overlay), as long as it is docker2-only and the
  list of disabled integrations is written down.
- The probe's exact checks, beyond the list above.
- Stub tests for the runner and the probe in `bin/tests`, in the style of the existing suites.

## Execution

In parallel lanes: (A) the replica on docker2 with its overlay, and the probe run there; (B) the drill runner with
stub tests; (C) the probe with stub tests. Then the drills on the replica, one fix wave, the release, and the
activation.

## Appendix: evidence (replica on docker2, production data)

Numbers only; the summaries are in `stage-e-evidence/`.

| Drill | Round A (main2) | Round B (main3: drain grace, poll 1 s) | Confirmation (main3, runner round 3) |
|---|---|---|---|
| release | PASS, write pause 8.0 s, 0 failed | PASS, 8.4 s, 0 failed | PASS, 7.5 s, 0 failed |
| rollback | PASS, 8.3 s, **1 refused save (503)** | 10.3 s, **0 failed** (limit then 10 s; raised to 12 s) | PASS, 10.6 s, 0 failed |
| kill | PASS, takeover 36.4 s | PASS, 37.4 s, 0 failed | — |
| pause | PASS, 26.7 s, 1 failed write (502) | takeover 27.1 s; exit 3 happened but was not observed (event history evicted; runner fixed) | PASS, 35.2 s, exit 3 observed live; 1 in-flight save refused on resume |
| dbrestart | PASS, same holder and epoch | PASS | — |
| hold | PASS, 3.8 s after the clear (was 34.5 s) | PASS, 3.6 s | — |
| stackrestart | PASS, about 57 s per cycle | PASS, 55.4 / 56.2 / 56.5 s | — |
| real host reboot | — | PASS: the last active version (drill-b) came back, failover window untouched, steady 98 s from boot, 0 failed reads | — |

Probes: docker2 PASS; docker1 PASS (live-restore on, TimeoutStopSec infinity, shutdown-timeout WARN, boot-to-health 14.3 s).

Before stage E's promotion work (round 0) a planned release paused writes 10.7-12.6 s.
