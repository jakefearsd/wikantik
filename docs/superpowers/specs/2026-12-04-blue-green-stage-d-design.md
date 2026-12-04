# Blue/green releases, stage D (cutover) — design

Status: designed 2026-12-04; the owner asked for it to be built straight after design ("get stage D done, continue
directly into implementation"). Earlier stages: `2026-12-02-blue-green-stages-a-b-design.md` (A in 2.8.14, B in 2.8.16)
and `2026-12-03-blue-green-stage-c-design.md` (C in 2.8.17). Their decisions stay in force and are not restated.

## Intent

Stage C put the roles inside the app: a Postgres lease, a warm standby, readiness, and a drain when a container
stops. Nothing runs two containers yet. Stage D adds what a deployment needs to run them: a proxy that sends traffic
to the active container, a compose overlay for two app containers ("slots", named blue and green), scripts that
release, roll back and switch the topology, and the monitoring that tells the owner when failover happened or cannot
happen. Stage E turns it on in production and drills failover and rollback.

## Decisions the owner made

From 2026-12-02 and 2026-12-03 (in force): the spare is the previous version, kept warm; a short write pause at
cutover is acceptable; failover is automatic; one writer is guaranteed by the lease; clustering is opt-in and one
container stays the default; a failover of a few minutes is acceptable; no automatic failback.

From 2026-12-04:

1. **Do not activate it yet.** Production (docker1) stays on one container until stage E is ready to deploy. Stage D
   ships the tooling dark. This also proves, release by release, that clustering stays optional.
2. Ask only when necessary. The calls this design makes on the owner's behalf are marked *(call)*.

## Goals

1. **Opt-in, one command each way.** `bin/remote.sh topology bluegreen` switches a deployment to two containers;
   `bin/remote.sh topology single` switches it back. A deployment that never runs the command behaves exactly as
   today: the same compose files, containers, ports, scripts and output for `deploy`, `rollback`, `status`, `logs`.
2. **A release in blue/green costs a write pause of seconds and no failed reads.** The new version starts as the
   standby beside the active one; only when it is healthy is the active one stopped, so the new one takes over. The
   proxy holds requests during the switch instead of failing them. The old version restarts as the warm spare.
3. **A broken new version never takes traffic.** It fails while it is the standby; the active container is untouched,
   and the spare slot gets its old image back.
4. **Rollback is a handover to the spare,** in seconds.
5. **The scripts refuse unsafe states:** a slot image without lease support, a handover while the hold is set, a
   handover with no healthy standby.
6. **Monitoring sees both containers** and alerts when no container is active, when there is no spare, when an
   unplanned failover happened, when the hold is set, and when the active container is late renewing.
7. **A hung active container recovers on its own** once the standby has taken over (stage C left this to stage D).

## Non-goals

- Turning it on in production, and failover or rollback drills against production (stage E).
- More than one host; the cloud overlay (`docker-compose.cloud.yml`) and bare-metal installs. The overlay rides on the
  `prod` compose files only. *(call: the cloud overlay has its own Caddy with TLS; joining the two is later work.)*
- TLS on the new proxy. Cloudflare's tunnel ends TLS before docker1, as today.
- Sticky sessions or the standby serving reads (stage C non-goal).
- Deploying jakemon's changes. They are committed to the jakemon repository and deployed with stage E.

## Anti-goals

- Two writers at any moment, including during `topology bluegreen` and `topology single`, and when a slot runs a
  release older than stage C.
- A single-topology deployment changing in any way a test or the owner could see.
- A script that reports success while no container is active, or while the running containers are not the images it
  claims.

## Approaches considered

**Proxy.** (a) Caddy, already pinned in this repository's cloud overlay, with active health checks on
`/api/health/ready` and `lb_try_duration` to hold requests while no upstream is ready. (b) HAProxy: equally capable,
a new tool for this stack. (c) nginx: open-source nginx has no active health checks. **Chosen: Caddy** *(call)*.

**How a release hands over.** (a) `POST /admin/ha/step-down`: needs admin credentials in the script. (b) Stop the
active container: stage C's drain listener runs the same planned handover on SIGTERM. **Chosen: (b)**, no
credentials anywhere *(call)*.

**Where the release logic runs.** (a) Inline ssh strings in `bin/remote.sh`, as single-mode deploy does today: hard
to test, and the remote copy of the logic would not exist. (b) A script on the deployment host, `bin/bluegreen.sh`,
that `remote.sh` ships and calls. **Chosen: (b)** *(call)*: it runs where Docker runs, it can be tested with a stub
`docker`, and an operator on docker1 can run it directly.

**Which image each slot runs.** (a) A generated compose file. (b) Fixed tags `wikantik:blue` and `wikantik:green`
that the scripts move. **Chosen: (b)** *(call)*: the overlay stays static, and `docker images` shows each slot's image.

**How a slot gets lease mode.** (a) New entrypoint variables written into the properties file: the 2.8.17 image's
entrypoint does not know them, so a 2.8.17 slot would start in single mode, as a second writer. (b) `JAVA_OPTS` with
`-Dwikantik.ha.mode=lease -Dwikantik.ha.holderId=<slot>`: the 2.8.17 image already honours `-D` overrides (the stage
C two-node IT starts nodes exactly that way), and the image sets only `CATALINA_OPTS`, so nothing is clobbered.
**Chosen: (b)**.

## D1. Compose overlay `docker-compose.bluegreen.yml`

Rides on `docker-compose.yml` + `docker-compose.prod.yml`. Contents:

- `wikantik` gains `profiles: ["single"]`, so `up` in blue/green never starts it.
- `wikantik-blue` and `wikantik-green`: the prod `wikantik` service, with these differences only:
  - `image: wikantik:blue` / `wikantik:green`; no `build`.
  - no `ports` (only the proxy publishes); `expose: ["8080"]`.
  - `environment` adds `JAVA_OPTS: "-Dwikantik.ha.mode=lease -Dwikantik.ha.holderId=blue"` (or `green`) and
    `WIKANTIK_MIGRATIONS: check` (migrations are a release step, D4).
  - their own volumes for the work folder, logs and profiling: `wikantik-work-blue`, `wikantik-logs-blue`,
    `wikantik-profiling-blue` (and `-green`). The page folder bind mount is shared.
  - every other key the prod service sets is repeated: `restart: always`, `stop_grace_period: 30s`, logging, memory
    limit 3G, `WIKANTIK_JVM_MAX_RAM_PERCENTAGE: "50"`, `extra_hosts`, `env_file`, `POSTGRES_HOST`/`PORT`,
    `depends_on: db healthy`, the `/api/health` healthcheck.
- `proxy`: `caddy` (the current 2.x Alpine image, pinned by tag and digest like the db image), `restart: always`,
  logging, memory limit 128M, publishes `${WIKANTIK_HOST_PORT:-8080}:8080`, mounts `./docker/proxy/Caddyfile` read-only.

Compose cannot inherit across files, so the slot keys repeat the prod service's. **A drift test guards this**
(D8): each slot's resolved config must equal the prod `wikantik` service's except for the listed differences.

Container names follow from the project (`repo` on docker1): `repo-wikantik-blue-1`, `repo-wikantik-green-1`,
`repo-proxy-1`. jakemon's existing `repo-.+` log labelling covers them.

## D2. Proxy `docker/proxy/Caddyfile`

- Global: `admin off`; `auto_https off`; `servers { trusted_proxies static private_ranges }`, so Caddy keeps the
  `X-Forwarded-Proto` that the Cloudflare tunnel connector sends from the LAN (Tomcat's `RemoteIpValve` reads it to
  decide `isSecure()`). `CF-Connecting-IP` and `Host` pass through unchanged (Caddy's default).
- One site on `:8080`: `reverse_proxy wikantik-blue:8080 wikantik-green:8080` with `lb_policy first`,
  `health_uri /api/health/ready`, `health_interval 2s`, `health_timeout 2s`, `health_status 200`,
  `lb_try_duration 30s`, `lb_try_interval 250ms`, `flush_interval -1`. No passive health checks *(call: a 503 from
  the active container's own back-pressure must not take it out of rotation)*.
- Caddy's health checks reach the containers from the compose network (172.16/12), which `InternalNetworkFilter`
  allows, and `HaRoleFilter` passes `/api/health/ready` on every role.

Effects: traffic goes only to the container whose readiness is 200; while none is (promotion, a few seconds),
requests wait up to 30 s; requests that reach a draining container's write path get its `503` with `Retry-After`
(the accepted write pause).

## D3. App changes (Wikantik)

1. **A hung active container exits once the lease is taken** (stage C gap). In `RoleMachine.activeTick`, when the
   probe fails **and** the deadline has passed, read the lease row. If its holder or epoch is no longer this
   container's, it is a lost lease: same path as a failed renew (`ha.lease_lost`, exit code 3, compose restarts it as
   a standby). A failed read does nothing (a database outage must never cause an exit). While the row is still ours,
   nothing changes.
2. **After a host restart, the version that was last active wins the race** *(call)*. Both slots start together
   and race for the expired lease; without a rule either could win, and the loser of the last failover winning would
   be an automatic failback, which the owner ruled out. Rule: a standby whose JVM has run less than 5 minutes, and
   whose version string differs from the row's `holder_version`, waits one extra lease period before taking an
   **expired** lease. Versions compare as plain strings; a missing `holder_version` means no extra wait. A released
   lease (planned handover) is taken at once as today, and an ordinary failover (the spare has run for more than 5
   minutes) is not slowed. If the container that was last active never comes back, the other takes over one lease
   period later.
3. **Two new metrics** (lease mode only, like the others):
   - `wikantik_ha_hold`: 1 when this container's latest read of the lease row showed the hold set, else 0. The
     standby reads every poll; the active reads only in rule 1, so an active alone reports 0.
   - `wikantik_ha_promotions_total{kind="planned"|"unplanned"}`: counted when this container acquires the lease.
4. **Admin audit** for `POST /admin/ha/step-down`, `POST /admin/ha/hold` and `DELETE /admin/ha/hold`, through
   `RestAuditSupport.recordAdminAudit` like the other admin resources, with the outcome.
5. **The drain endpoint waits for a step-down already in progress** (stage C minor). When `/api/health/drain` finds a
   drain running (`ALREADY_DRAINING`), it waits for that drain to finish, at most 20 s (the listener allows 25 s),
   then answers. Today it answers at once and Tomcat stops mid-drain.
6. **`ToolsAccessFilter` runs after `web.xml` filters** (stage C minor): register it with `isMatchAfter=true`, as the
   MCP access filters are, so a standby answers `/tools/*` with `503` from `HaRoleFilter` before any key lookup or
   rate-limit charge.

7. **A restarted slot catches up on what changed while it was down.** Today the first catch-up diffs against a
   page listing taken during boot, and a Lucene index that already exists only gains missing pages, so pages changed
   or deleted while the container was down stay stale in its indexes. Fix, lease mode only: a container saves the
   page listing its indexes reflect to its work folder (`ha/page-listing.json`): a standby after each catch-up whose
   page pass succeeded, and an active container at a clean shutdown or step-down, after writes stopped. At boot in
   lease mode the first catch-up diffs against the saved listing when there is one (else the boot listing, as today).
   A crash leaves an older saved listing, which only makes the catch-up larger, never wrong. The catch-up re-processes
   those pages through every local index it already refreshes (search, references, Page Graph, cluster index, and the
   ontology store if it is among them; if it is not, add it). Single mode is unchanged.
8. **An image says it supports lease mode.** The `Dockerfile` adds the label `com.wikantik.ha.lease-supported="true"`,
   so local builds (which carry no release version label) qualify. Published 2.8.17 images qualify by their version
   label (D4).

Metrics 3 and the slot identity (D6) bind jakemon: a new `SA-39` entry in `SimpleAgilityDecisionLog` and additions
to `SimpleAgilityTelemetryContract` §5.

## D4. `bin/bluegreen.sh` (runs on the deployment host, in the compose project folder)

The one place that knows the topology. `remote.sh` ships it and calls it over ssh; an operator may run it on docker1.

**Topology marker:** the file `.topology` in the project folder holds `bluegreen`; absent (or `single`) means single.

**Compose invocation:** `docker compose -f docker-compose.yml -f docker-compose.prod.yml -f
docker-compose.bluegreen.yml` (same project name as `container.sh -e prod`).

**How it learns the state:**
- a slot's role: `docker exec <container> curl -s -o /dev/null -w '%{http_code}' localhost:8080/api/health/ready`
  plus the JSON role; health from `/api/health`.
- the lease row: `psql` in the db container: `holder`, `epoch`, `released`, `hold`, `holder_version`, `expires`.
  The holder id starts with the slot name (`blue-…`, `green-…`).
- a slot image's version: the label `org.opencontainers.image.version`.

**Lease support:** an image qualifies when it carries the label `com.wikantik.ha.lease-supported=true` (D3.8), or
its `org.opencontainers.image.version` label is a release `X.Y.Z` at or above `2.8.17`. Every subcommand that starts a
slot refuses any other image before it starts anything. This check is the guard: a slot that came up in single mode
would answer readiness 200 and get traffic from the proxy within seconds.

**A healthy standby** means `/api/health` answers 200 **and** `/api/health/ready` answers 503 with role `standby`
(the only check that works on a standby: `HaRoleFilter` answers every other path but `/metrics` and `/admin/ha*`
with 503, and `/admin/ha` needs credentials). A slot answering readiness 200 while another slot is active is removed
at once and the command fails, loudly.

**Containers that must stay down are removed, not stopped.** Every service uses `restart: always`, and Docker restarts
a stopped `always` container when the daemon restarts (a host reboot). So `enable` removes the single `wikantik`
container, `disable` removes the proxy and both slots, `rollback` removes the slot it left before recreating it, and
every failure path removes what it must not leave running. A slot stopped briefly during `release` (step 5 to step 7)
is fine: if the daemon restarts it, it comes back as a standby. (The volumes always stay.)

**Subcommands** (all print one line per step; exit 0 success, 1 failure, 2 usage):

- `status`: topology; per slot: container state, image version, health, role; the lease row; the proxy's state.
  `--json` for scripts.
- `active` / `spare`: print the slot service name (`wikantik-blue` or `wikantik-green`) or fail.
- `enable` (single → blue/green). Downtime ≈ the drain of the single container plus a promotion, about 20 s:
  1. Refuse unless the running `wikantik` image meets the floor.
  2. Set the hold (`UPDATE ha_lease SET hold = true`), so no slot can take the lease yet.
  3. Tag the running image `wikantik:blue` and `wikantik:green`; start `wikantik-blue`; wait until it is a healthy
     standby (timeout `HEALTH_TIMEOUT`, default 300 s). On failure: stop it, clear the hold, fail; the single
     container never stopped.
  4. Stop and remove `wikantik` (its drain answers at once in single mode); start `proxy`.
  5. Clear the hold with the same SQL the app uses (`hold = false`, and `last_unplanned_takeover = NULL` when the
     hold was set). Blue acquires the free lease within one poll and promotes.
  6. Wait until blue's readiness is 200 (60 s). On failure: remove blue and the proxy, start `wikantik` again
     (recreated from the same image), clear the hold, fail.
  7. Start `wikantik-green`; wait until it is a healthy standby (a failure here is a warning: the wiki runs without a
     spare and `status` says so). Write `.topology`.
- `disable` (blue/green → single). Downtime ≈ a full start of one container (about 90 s); the owner accepted a short
  outage for leaving the topology *(call)*:
  1. Note the active slot's image; set the hold; remove the spare, then the active (stopped first, so its drain
     releases the lease), then the proxy.
  2. Remove the `wikantik-work` volume: it has been frozen since `enable`, and a single-mode start does not catch up
     on pages changed meanwhile, so the single container rebuilds its indexes from scratch *(call: a longer warm-up
     once, instead of a stale search)*.
  3. Tag that image `wikantik:latest`; start `wikantik` (single mode); wait for `/api/health`. On failure: remove it,
     start the proxy and the old active slot again, clear the hold, fail.
  4. Clear the hold; remove `.topology`. Slot volumes stay.
- `release IMAGE` (used by `remote.sh deploy` and `rollback --to`):
  1. Refuse if the hold is set, if no slot is active, or if `IMAGE` is below the floor.
  2. Remember the spare slot's current image id. Tag `IMAGE` as the spare slot's tag.
  3. Run migrations with the new image (`compose run --rm --no-deps <spare> migrate`).
  4. Recreate the spare slot with the new image; wait until it is a healthy standby reporting lease mode. On failure:
     tag the remembered image back, recreate the spare with it, fail. The active container never stopped.
  5. Check the hold again; stop the active slot (compose `stop`, 30 s grace: the drain listener hands the lease over).
  6. Wait until the new slot's readiness is 200 (60 s). On failure: start the old active slot again (it comes back
     as the standby and takes the lease when it is free or expires) and fail, saying which slot is active.
  7. Start the old active slot again, as the spare; wait until it is a healthy standby. A failure here is a warning.
- `rollback`: hand over to the spare. Refuse if the hold is set or the spare is not a healthy standby. Stop and
  remove the active slot; wait for the spare's readiness 200; then tag the removed slot with the new active's image
  and create it as the spare, so a warm spare exists again *(call: the image rolled back from stays tagged by version for
  inspection, but does not stay warm, so it can never become active by a failover)*.

- `reset-lease`: after a database restore, `UPDATE ha_lease SET hold = false, released = true` so a slot takes the
  restored row at once instead of waiting out a stale holder or a restored hold.

**Configuration of the spare.** `release` recreates only the slot it upgrades; the old active slot restarts with the
container it had, so its configuration (the `.env` of its own release) stays with its version. That is the intent:
the spare is the previous version as it ran. `rollback` creates the vacated slot from current files.

A deploy lock is not this script's job: `remote.sh` holds its lock around every call.

## D5. `bin/remote.sh`, `bin/container.sh`, `bin/deploy-release.sh`

- `remote.sh deploy` and `remote.sh rollback` also rsync `bin/container.sh`, `bin/bluegreen.sh`,
  `docker-compose.bluegreen.yml` and `docker/proxy/Caddyfile` every time, so the remote tooling is never stale.
- `remote.sh deploy` reads the remote `.topology`. **Single:** unchanged. **Blue/green:** steps 1–6a unchanged (build
  or pull, ship, schema check, version tag, rollback tag); step 7 onwards becomes `bin/bluegreen.sh release
  wikantik:latest`; the final health poll (`HEALTH_URL`, through the proxy) stays. On failure no auto-rollback beyond
  what `release` did itself: the active container never changed.
- The schema check finds "the version running now" from the active slot's image in blue/green (today: the `wikantik`
  container's).
- `remote.sh rollback` in blue/green: no `--to` → `bluegreen.sh rollback`; `--to X.Y.Z` → schema check in rollback
  mode, then `bluegreen.sh release wikantik:X.Y.Z`.
- New `remote.sh topology [single|bluegreen]`: no argument prints the topology; with one, takes the deploy lock,
  rsyncs the files above and runs `bluegreen.sh enable` / `disable`.
- `remote.sh status` adds `bluegreen.sh status` in blue/green.
- `container.sh -e prod` reads `.topology`; in blue/green it adds the overlay, and the service name `wikantik` given
  to `logs`, `shell`, `restart`, `migrate` or `ps` means the active slot (`bluegreen.sh active`); with no active slot
  it fails and names the two slots. `restart wikantik` therefore hands over to the spare and brings the old active
  back as the standby. `up` in blue/green runs `up -d --no-recreate`: it starts what is missing and never recreates a
  running slot (recreating is `release`'s job; a blind recreate of both slots would be an outage). `down` stops
  everything, as today.
- `remote.sh restore` in blue/green runs `bluegreen.sh reset-lease` after the restore and before `up`.
- `bin/prune-releases.sh` never removes an image tagged `wikantik:blue` or `wikantik:green`.
- `deploy-release.sh` is unchanged (it calls `remote.sh deploy`).

## D6. Monitoring (jakemon repository)

- **Scrape every Wikantik container, not port 8080** *(call)*: in `hosts/docker1/apps.alloy`, replace the static
  `host.docker.internal:8080` target with Docker discovery of containers in compose project `repo` whose service is
  `wikantik`, `wikantik-blue` or `wikantik-green`, on their container address, port 8080. Labels: `job="wikantik"`,
  `service="wikantik"`, `service_instance="wiki-prod"`, `slot="single"|"blue"|"green"`, `instance` = the compose
  service name. In single mode this scrapes the same container as today. Through the proxy, port 8080 would show only
  whichever container is active.
- **Alert rules** `central/prometheus/rules/wiki_ha.yml` (lease mode only: the `wikantik_ha_*` series exist only
  there), each with a runbook section and a promtool test:
  - `WikiHaNoActive` (critical): HA series present and no container reports `role="active"` for 2m.
  - `WikiHaTwoActive` (critical): more than one container reports `role="active"` for 1m.
  - `WikiHaNoSpare` (warning): HA series present and no container reports `role="standby"` for 15m.
  - `WikiHaFailover` (warning): `increase(wikantik_ha_promotions_total{kind="unplanned"}[15m]) > 0`.
  - `WikiHaHoldSet` (warning): `max(wikantik_ha_hold) == 1` for 2m: automatic failover is blocked until someone
    clears the hold.
  - `WikiHaRenewLate` (warning): `max(wikantik_ha_seconds_since_renew) > 20` for 1m: the active container refuses
    writes.
- A runbook `docs/runbooks/IncidentWikiHa.md` covering each alert.
- jakemon's own conventions apply there (its `CLAUDE.md`, `bin/validate.sh`, promtool tests).

## D7. Documentation and contract

- `docs/admin/WikantikOperations.md`: a new section on the blue/green topology (what it is, `topology`, release,
  rollback, status, the hold, what each alert means, how to leave it), cross-linked from §1.25 (lease mode).
- `docs/admin/DockerDeployment.md`: a pointer to that section.
- CHANGELOG lines (`Unreleased`).
- Wiki: `SA-39` entry in `SimpleAgilityDecisionLog` (slot container names and the `slot` label, the two metrics, the
  proxy routing on readiness, the alert names); `SimpleAgilityTelemetryContract` §5 additions;
  `BlueGreenReleasesDesign` stage D row and status line.

## D8. Testing

| Part | Proof |
|---|---|
| D1 | `bin/tests/test-compose-bluegreen.sh` (stub style: `docker compose config` only): each slot equals the prod `wikantik` service except the listed keys; only `proxy` publishes the host port; `wikantik` is profile-gated in the overlay; base+prod without the overlay is unchanged (no `proxy`, no slots, `wikantik` publishes 8080) |
| D3.1, D3.2, D3.3 | `RoleMachine` tests on the fake clock and fake store: past the deadline with a failing probe, a row naming another holder or epoch → lease lost; same row → nothing; a failed read → nothing; probe failing before the deadline → no read. Boot preference: young + different version + expired row → waits one more lease period; old enough, or same version, or no `holder_version`, or released row → no extra wait. Metric values for hold and promotions |
| D3.7 | `StandbyCatchUp` / `PageListingSnapshot` tests: a saved listing round-trips; at boot with a saved listing, pages changed, added and deleted since it are re-processed; a failed page pass saves nothing; an active container saves at shutdown; single mode reads and writes no file. The two-node IT gains a case: stop the standby, change and delete pages on the active, start the standby, and search on it (after promotion) finds the change and not the deleted page |
| D3.8 | The `Dockerfile` carries the label (checked in `test-compose-bluegreen.sh` by reading the `Dockerfile`) |
| D3.4 | `AdminHaResource` tests: each action writes one audit entry with its outcome |
| D3.5 | `HaDrainServlet` test: a drain in progress → the second request answers only after it finishes, and gives up at the bound |
| D3.6 | A test that `ToolsServerInitializer` registers with `isMatchAfter=true`; `ToolsServerAccessIT` still passes |
| D4, D5 | `bin/tests/test-bluegreen.sh` with a stub `docker` on `PATH` that records calls and answers from a scripted state: the step order of `enable`, `disable`, `release`, `rollback`, `reset-lease`; every refusal (no lease support, hold, no active, unhealthy spare, a slot answering ready 200 beside the active); every failure path restores what it promised and leaves no stopped container that must stay down. `test-remote.sh` and `test-container.sh` gain: single topology output unchanged; blue/green dispatch; the `wikantik` → active slot mapping; `up` → `--no-recreate`; `restore` → `reset-lease`; the rsync list; `prune-releases.sh` keeps the slot tags |
| End to end | `bin/e2e/bluegreen-e2e.sh`, opt-in (`bin/run-tests.sh --module bluegreen`, and run by `--all`): with the locally built image, in its own compose project on spare ports, with genai off: start single → `enable` → `release` (to the same image under another tag) while a loop of reads through the proxy counts failures (must be 0) → `rollback` → `docker kill` the active slot → the spare is active within 90 s, and the killed slot restarts as the standby → `docker restart` both slots at once (a host reboot in small) → exactly one slot is active within 120 s and the other is a standby (both run one build, so which wins is the unit tests' business) → `disable` → single serves, and no slot or proxy container is left. Also: a request through the proxy carrying `CF-Connecting-IP` and `X-Forwarded-Proto: https` is seen by Tomcat with that client address and as secure |
| D6 | promtool rule tests in jakemon for each alert, firing and not firing; `bin/validate.sh` |

## Stage E (for orientation only)

Deploy jakemon's changes, switch docker1 with `remote.sh topology bluegreen`, and drill: a release, a rollback, a
killed active container, a frozen one (`docker pause`), a database restart, and the hold.
