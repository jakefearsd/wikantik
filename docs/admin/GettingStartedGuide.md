# Getting Started with Wikantik

This guide is for administrators and developers deploying Wikantik for the first
time, and is the entry point to the rest of the admin docs. It walks you from a
fresh clone to a running wiki you can log into, over two paths:

- **[Path A — Docker Compose](#path-a--docker-compose-fastest)** — the fastest way
  to a running instance. One config file, one command. Best for evaluating
  Wikantik or running it as an appliance.
- **[Path B — Without Docker](#path-b--without-docker)** — runs `Wikantik.war`
  as a Java process against your own PostgreSQL, for example as a systemd
  service.

Both paths end at the same place: a wiki at **http://localhost:8080/** where you
log in as **`admin` / `admin123`** and are immediately required to choose a new
password. See [First login](#first-login-set-your-admin-password).

> **Which should I pick?** If you just want to see Wikantik running, use Path A —
> it needs only Docker. If you run your own server without Docker, use Path B. If
> you intend to change code, see [Developing from a checkout](#developing-from-a-checkout).

---

## Before you start

Clone the repository and `cd` into it:

```bash
git clone <your-fork-or-mirror-url> wikantik
cd wikantik
```

### Prerequisites

| Path | You need |
|------|----------|
| **A — Docker** | Docker Engine with the Compose plugin (`docker compose version`). Nothing else. |
| **B — Without Docker** | Java **25+**, PostgreSQL **15+** with pgvector, `psql` and `unzip`. No Maven or Node: the WAR is already built. |
| **Developing** | Java JDK **25+**, Maven **3.9+**, Node.js **20.19+** (or **22.12+**) + npm, PostgreSQL **15+**. Docker is also needed if you want `bin/deploy-local.sh` to start its local embedding container. |

Why Node for a Java app? The WAR build compiles the React frontend with Vite;
`mvn` runs `npm install` + `vite build` automatically, so npm must be on your
`PATH`. Verify the developer toolchain in one shot:

```bash
java -version && mvn -version && node --version && npm --version && psql --version
```

---

## Path A — Docker Compose (fastest)

The stack is two containers: PostgreSQL (the `pgvector/pgvector:0.8.7-pg19` image;
the `vector` extension is required by search and embeddings) and the
Wikantik app. `bin/container.sh` builds the app image from the `Dockerfile`
(`bin/container.sh build`), and on first start the app container runs database
migrations, seeds the admin account, and starts the wiki. Path A uses the base
compose file only (`-e base`); the default `dev` environment of
`bin/container.sh` adds `docker-compose.dev.yml`, which builds `Dockerfile.dev`
and bind-mounts a prebuilt `wikantik-war/target/Wikantik.war`, so it needs a
Maven build first.

### 1. Create your `.env`

The compose files read a gitignored `.env`. Copy the template and set a real
database password:

```bash
cp .env.example .env
```

Edit `.env` and change **one** required value:

```ini
POSTGRES_PASSWORD=CHANGEME   # ← set this to a real password
```

Everything else has a working default (`POSTGRES_DB=wikantik`,
`POSTGRES_USER=wikantik`, `WIKANTIK_BASE_URL=http://localhost:8080/`). Leave them
unless you have a reason to change them.

> **Heads-up:** the same `.env` drives both deployment paths. The app connects to
> PostgreSQL as `POSTGRES_USER` / `POSTGRES_PASSWORD`, so whatever you set here is
> what the database is created with — keep them consistent.

### 2. Build and start

```bash
bin/container.sh build
bin/container.sh -e base up -d
```

The build (first time: several minutes — it compiles Java + the React frontend)
tags the image `wikantik:latest`. `up -d` starts PostgreSQL, waits for it to be
healthy, runs migrations, seeds the admin account, and starts the app. Watch
progress with:

```bash
bin/container.sh -e base logs -f wikantik
```

On a fresh database the startup log ends with a first-login banner:

```
============================================================
 Wikantik first start: log in at http://localhost:8080/
   Username: admin
   Password: admin123
 You will be required to choose a new password on first login.
============================================================
```

### 3. Verify and log in

```bash
curl -fsS http://localhost:8080/api/health    # → 200 with a JSON health body
```

Open **http://localhost:8080/** and continue to
[First login](#first-login-set-your-admin-password).

### Managing the stack

`bin/container.sh` wraps `docker compose` for the canonical service set. Pass
`-e base` to every command so it targets the same compose files as step 2:

```bash
bin/container.sh -e base ps                 # container status
bin/container.sh -e base logs -f            # follow app logs
bin/container.sh -e base down               # stop (keeps data volumes)
bin/container.sh -e base down --volumes     # stop AND delete the database — full reset
```

Run `bin/container.sh --help` for the other subcommands (`restart`, `shell`,
`psql`, `migrate`, `backup`, `restore`, `smoke-test`).

Port 8080 already in use on this machine? Set
`WIKANTIK_HOST_PORT=18080` in `.env` and the container publishes there instead.

For production container deployment (the backup sidecar, remote hosts, reverse
proxy, TLS), see **[DockerDeployment.md](DockerDeployment.md)**.

---

## Path B — Without Docker

You need four things: `Wikantik.war`, a settings folder, the `POSTGRES_*`
variables and a database that `bin/db/migrate.sh` has brought up to date. Then
`bin/wikantik-run.sh` starts the wiki in the foreground. The server (an embedded
Tomcat) and the PostgreSQL driver are inside the WAR. Do not put the WAR into a
Tomcat of your own; that is not supported.

The layout used below:

| Path | Holds |
|------|-------|
| `/opt/wikantik/bin/` | `wikantik-run.sh` and `db/` (migrations) from the source repository |
| `/var/lib/wikantik/` | `Wikantik.war`, the settings folder `conf/`, `pages/`, `data/`, `logs/` |
| `/etc/wikantik/wikantik.env` | database password and Java options |

### 1. Get the files

Download `Wikantik.war` from the
[GitHub release](https://github.com/jakefearsd/wikantik/releases) you want, and
take the scripts from the same tag of the repository:

```bash
git clone --branch vX.Y.Z https://github.com/jakefearsd/wikantik.git
sudo useradd --system --home-dir /var/lib/wikantik --shell /usr/sbin/nologin wikantik
sudo install -d /opt/wikantik/bin
sudo cp -r wikantik/bin/wikantik-run.sh wikantik/bin/db /opt/wikantik/bin/
sudo install -d -o wikantik -g wikantik /var/lib/wikantik \
    /var/lib/wikantik/conf /var/lib/wikantik/pages /var/lib/wikantik/data
sudo cp Wikantik.war /var/lib/wikantik/
sudo cp wikantik/docs/wikantik-pages/*.md /var/lib/wikantik/pages/   # optional: the project's own wiki, about 1,200 pages
sudo chown -R wikantik:wikantik /var/lib/wikantik
```

### 2. Create the database

On a new server, `bin/db/install-fresh.sh` creates the database and the
application role, installs `pgvector` and runs all migrations (which seed the
`admin` account). Run it as a PostgreSQL superuser:

```bash
sudo -u postgres PGHOST=/var/run/postgresql DB_NAME=wikantik DB_APP_USER=wikantik \
    DB_APP_PASSWORD='choose-a-real-password' \
    /opt/wikantik/bin/db/install-fresh.sh --no-migrate-role
```

`--no-migrate-role` runs the migrations as the superuser. For a separate
`migrate` role that owns the schema, omit the flag and pass
`DB_MIGRATE_PASSWORD`; see [DatabaseMigrations.md](DatabaseMigrations.md).

The start script never changes the schema. After every upgrade run
`bin/db/migrate.sh` before you start the wiki.

The wiki opens up to 90 connections (`POSTGRES_POOL_MAX_TOTAL`), so set
PostgreSQL's `max_connections` above that, or lower the pool; see
[PostgreSQL.md](PostgreSQL.md#connection-pool).

### 3. Write the settings folder

The folder comes first on the class path, so its files win over the ones inside
the WAR. Create `/var/lib/wikantik/conf/wikantik-custom.properties`:

```properties
wikantik.baseURL = http://localhost:8080/
wikantik.fileSystemProvider.pageDir = /var/lib/wikantik/pages
wikantik.basicAttachmentProvider.storageDir = /var/lib/wikantik/pages
wikantik.workDir = /var/lib/wikantik/data
wikantik.use.external.logconfig = true
```

Every other key is listed in the
[Configuration Reference](../ConfigurationReference.md). Two more files are
optional:

- `log4j2.xml` — copy `wikantik-war/src/main/config/local/log4j2.xml.template`
  from the repository. It writes `wikantik.log` and `security.log` to
  `/var/lib/wikantik/logs/`. It is made for development: on a server, set the
  loggers `com.wikantik.auth` and `com.wikantik.providers` to `INFO` and remove
  `%highlight{...}` from the console pattern. See [LoggingConfig.md](LoggingConfig.md).
- `wikantik-mcp.properties` — overrides for the MCP servers, such as rate limits.

Without an embedding service the wiki searches with BM25 only. To add one, set
`wikantik.search.embedding.base-url` to an Ollama that serves the model in
`wikantik.search.embedding.model`.

### 4. Set the environment and start

Create `/etc/wikantik/wikantik.env`, readable by root only:

```ini
POSTGRES_HOST=localhost
POSTGRES_PORT=5432
POSTGRES_DB=wikantik
POSTGRES_USER=wikantik
POSTGRES_PASSWORD=choose-a-real-password
JAVA_OPTS=-Xmx2g
```

`POSTGRES_HOST` defaults to `db`, so set it. To start the wiki by hand, for a first test:

```bash
sudo -u wikantik env POSTGRES_HOST=localhost POSTGRES_PASSWORD='...' \
    /opt/wikantik/bin/wikantik-run.sh /var/lib/wikantik/Wikantik.war /var/lib/wikantik/conf
```

The script unpacks the WAR to `Wikantik.war.unpacked` beside it (again only when
the WAR changes), writes `logs/` and `work/` beside the settings folder, and then
becomes the Java process. Java options come from `JAVA_OPTS`, then
`CATALINA_OPTS`, then extra arguments. `bin/wikantik-run.sh --help` lists
everything it reads.

`java -jar` also starts the wiki, but without a settings folder: `log4j2.xml` and
`wikantik-mcp.properties` are not read. All options go before `-jar`, and the
`POSTGRES_*` variables must be set:

```bash
java --add-modules=jdk.incubator.vector -Dserver.tomcat.basedir=/var/lib/wikantik \
    -Dwikantik.custom.config=/var/lib/wikantik/conf/wikantik-custom.properties \
    -jar Wikantik.war
```

If the port is taken the process exits with code 1 before it opens any data. Stop
this first wiki with Ctrl-C before you go on to step 5.

### 5. Run it as a systemd service

`/etc/systemd/system/wikantik.service`:

```ini
[Unit]
Description=Wikantik
After=network-online.target postgresql.service
Wants=network-online.target

[Service]
Type=exec
User=wikantik
Group=wikantik
WorkingDirectory=/var/lib/wikantik
EnvironmentFile=/etc/wikantik/wikantik.env
ExecStart=/opt/wikantik/bin/wikantik-run.sh /var/lib/wikantik/Wikantik.war /var/lib/wikantik/conf
KillSignal=SIGTERM
TimeoutStopSec=45
SuccessExitStatus=143
Restart=on-failure

[Install]
WantedBy=multi-user.target
```

```bash
sudo systemctl daemon-reload
sudo systemctl enable --now wikantik
journalctl -u wikantik -f        # console output
```

`143` is Java's exit code after SIGTERM, so a normal stop is not a failure. Give
the stop at least 30 seconds.

### 6. Verify and log in

```bash
curl -fsS http://localhost:8080/api/health
```

Open **http://localhost:8080/** and continue to
[First login](#first-login-set-your-admin-password). The HTTP access log is
`/var/lib/wikantik/logs/access.<date>.log`, readable by root and the `wikantik`
user only; lines appear after a short delay. Search finds nothing during the first
minute after the first start, while the index is built.

The server speaks plain HTTP on port 8080. For HTTPS, put a reverse proxy in
front of it and add to `JAVA_OPTS`
`-Dwikantik.proxy.remoteIpHeader=X-Forwarded-For` (or the header your proxy
sets) and `-Dwikantik.proxy.address=` with the proxy's host name or address. Only
with the first does the wiki believe a client address and `X-Forwarded-Proto` it is
sent; without the second it believes them from every private address. Set `wikantik.baseURL` to the public URL.

### Upgrade

```bash
# take a backup first: see BackupAndRecovery.md
git -C wikantik fetch --tags && git -C wikantik checkout vX.Y.Z
sudo cp -r wikantik/bin/wikantik-run.sh wikantik/bin/db /opt/wikantik/bin/
sudo systemctl stop wikantik
sudo install -o wikantik -g wikantik Wikantik.war /var/lib/wikantik/Wikantik.war
sudo -u postgres DB_NAME=wikantik DB_APP_USER=wikantik PGUSER=postgres \
    PGHOST=/var/run/postgresql /opt/wikantik/bin/db/migrate.sh
sudo systemctl start wikantik
```

If you use a `migrate` role, run `migrate.sh` as that role instead; see
[DatabaseMigrations.md](DatabaseMigrations.md).

### Moving over from your own Tomcat

Releases up to 2.9.26 ran as a WAR in a Tomcat you installed yourself. Move the
contents of that install as follows, then remove the wiki from the old Tomcat so
that two wikis never run on the same data.

| Old place | New place |
|-----------|-----------|
| `ROOT.xml` (or your context file): database URL, `username`, `password` | `POSTGRES_HOST`, `POSTGRES_PORT`, `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD` |
| `ROOT.xml`: `maxTotal`, `maxIdle` | `POSTGRES_POOL_MAX_TOTAL`, `POSTGRES_POOL_MAX_IDLE`. The other pool settings are fixed |
| `ROOT.xml`: options after the `?` in the JDBC URL | `POSTGRES_URL_OPTIONS` |
| `lib/wikantik-custom.properties`, `lib/wikantik-mcp.properties` | the settings folder |
| `lib/log4j2.xml` | the settings folder; replace `${sys:catalina.base}` with `${sys:server.tomcat.basedir}` |
| `bin/setenv.sh`, `CATALINA_OPTS` | `JAVA_OPTS` (`CATALINA_OPTS` is still read) |
| `server.xml`: `RemoteIpValve` | `-Dwikantik.proxy.remoteIpHeader=<header>` and `-Dwikantik.proxy.address=<proxy>` |
| `server.xml`: connector port | `-Dserver.port=<port>` |
| `server.xml`: `maxThreads`, `acceptCount` | `-Dserver.tomcat.threads.max=`, `-Dserver.tomcat.accept-count=` (defaults 400 and 200) |
| `server.xml`: HTTPS connector | a reverse proxy in front of the wiki |
| Context path (WAR or context file name) | `-Dserver.servlet.context-path=/name`, and the same path in `wikantik.baseURL` |
| `context.xml` cookie settings, `lib/postgresql.jar` | nothing: built in |
| JNDI `mail/Session` resource | `mail.smtp.*` properties ([SendingEmailFromTheWiki.md](SendingEmailFromTheWiki.md)) |
| Container-managed sign-in (`web.xml` constraints and realm) | not available; use database accounts or [single sign-on](SingleSignOn.md) |

Keep your page directory and `wikantik.workDir`, and give the service user write
access to both.

---

## Developing from a checkout

`bin/deploy-local.sh` sets up and starts a wiki from your own build, in the
folder `run/` of the checkout (gitignored).

1. Create the database as in [step 2 of Path B](#2-create-the-database), using
   `bin/db/install-fresh.sh` from the checkout.
2. Build: `mvn clean install -DskipTests -T 1C`. Do not use
   `-Dmaven.test.skip`; it omits a test-jar other modules need.
3. Run `bin/deploy-local.sh`. With no `.env` it copies `.env.example` and stops.
   Set `POSTGRES_PASSWORD` to your `DB_APP_PASSWORD` and run it again.

The script creates the missing settings files in `run/conf/`, installs the WAR,
applies migrations, seeds the admin account and starts the wiki. Unless
`WIKANTIK_LOCAL_EMBEDDINGS=false`, it also starts a local Ollama container on
port 11434; the first run downloads the roughly 600 MB `qwen3-embedding:0.6b`
model. Without an embedder the wiki falls back to BM25-only search.

After a code change:

```bash
mvn clean install -DskipTests -T 1C
bin/redeploy.sh        # stop, install the WAR, migrate, start
```

`bin/local-app.sh start|stop|restart|status` controls the running wiki. Its
console output is `run/logs/wikantik.out`. More detail is in
[PostgreSQL.md](PostgreSQL.md).

---

## First login: set your admin password

A fresh install seeds exactly one account — **`admin` / `admin123`** — flagged so
that the first login **requires** choosing a new password before you can do
anything else. This is by design: no Wikantik install ever runs with a known
default credential past first contact.

1. Open **http://localhost:8080/** and log in with `admin` / `admin123`.
2. You are immediately routed to a **Set a new password** screen. Until you
   complete it, the API rejects every other request with
   `403 PASSWORD_CHANGE_REQUIRED` — this is expected, not a bug.
3. Enter `admin123` as the current password and choose a new one. Password rules
   follow NIST 800-63B (length-based, with a common-password blocklist).
   The new password must differ from the current one.
4. After the change you land on the wiki. That password is now yours; redeploys
   and restarts never reset it.

The same forced-change flow applies whenever an administrator sets or resets a
user's password, and when the "forgot password" email issues a temporary one.

> **Forgot the admin password?** Run the `UPDATE` at the top of
> `bin/db/seed-users.sql` in the wiki's database, restart the wiki, then log in
> with `admin123` and choose a new password.

---

## Common first-build pitfalls

| Symptom | Cause & fix |
|---------|-------------|
| `install-fresh.sh` exits: *"DB_MIGRATE_PASSWORD is not set"* | You passed neither `--no-migrate-role` nor `DB_MIGRATE_PASSWORD`. For local dev, add `--no-migrate-role`. |
| App starts but can't connect to the database / login fails for everyone | `POSTGRES_USER`/`POSTGRES_PASSWORD` in `.env` don't match the `DB_APP_USER`/`DB_APP_PASSWORD` you created the database with. Make them identical. |
| `bin/deploy-local.sh` exits: *"POSTGRES_PASSWORD is unset or still the .env.example placeholder"* | First run created `.env`; edit it, set a real `POSTGRES_PASSWORD`, re-run. This guard is what stops a config from shipping with a known default. |
| `npm not found` during the Maven build | Node.js 20.19+ (or 22.12+)/npm aren't installed or not on `PATH`. The WAR build needs them for the React frontend. |
| Port 8080 already in use | Container: set `WIKANTIK_HOST_PORT=18080` in `.env`. Without Docker: stop the other service, or add `-Dserver.port=18080` to `JAVA_OPTS` (checkout: `WIKANTIK_LOCAL_PORT`). |
| `403 PASSWORD_CHANGE_REQUIRED` on every API call after first login | Working as designed — finish the forced password change (see [First login](#first-login-set-your-admin-password)). |
| Container won't start: pgvector / `vector` extension errors | The DB image must be `pgvector/pgvector` (the base compose pins it). Don't substitute a plain `postgres` image. |
| Login works, then random logouts | In production behind a proxy, set `wikantik.cookieAuthentication=true` (remember-me) and ensure cookies aren't `SameSite=Strict`. Not an issue for plain localhost. |

---

## Next steps

Now that you're running:

- **Add users and groups** — admin panel at `/admin` (Users, Security).
- **Pull in external content** — the connector framework at `/admin/connectors`
  syncs websites, RSS/Atom feeds, sitemaps, Google Drive, GitHub, and
  Confluence spaces into machine-managed derived pages, on a per-connector
  schedule, with reader-facing provenance. See [Connectors.md](Connectors.md).
- **Single Sign-On (Google/OIDC/SAML)** — [SingleSignOn.md](SingleSignOn.md).
- **Backups & disaster recovery** — [BackupAndRecovery.md](BackupAndRecovery.md).
- **Production database workflow & migrations** — [DatabaseMigrations.md](DatabaseMigrations.md),
  [PostgreSQL.md](PostgreSQL.md).
- **API keys for agents and tools** — [ApiKeys.md](ApiKeys.md); the MCP tool lists live in
  [McpAgents.md](McpAgents.md).
- **Cloud deployment** — [CloudDeployment.md](CloudDeployment.md).
- **Agent/AI surfaces** (MCP servers, REST API, SCIM) — [McpAgents.md](McpAgents.md),
  [ScimProvisioning.md](ScimProvisioning.md), and the architecture map in
  [ProjectReference.md](../developer/ProjectReference.md).
- **Sending email** (password resets, notifications) — [SendingEmailFromTheWiki.md](SendingEmailFromTheWiki.md).

Welcome to Wikantik.
