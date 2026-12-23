---
name: local-setup
description: Use when setting up Wikantik on a fresh clone (database, WAR build, first local deploy) or applying database migrations by hand, e.g. against production
---

# Local setup and manual migrations

Moved from the root CLAUDE.md. Routine redeploys (`bin/redeploy.sh`) and the schema-change rule stay there.

## First-time setup (fresh clone)

```bash
# 1. Create the database, application role, and full schema in one step
#    (idempotent — safe to re-run). DB_APP_USER/DB_APP_PASSWORD must match
#    POSTGRES_USER/POSTGRES_PASSWORD in .env (step 4) or the app can't connect.
#    --no-migrate-role runs migrations as the superuser (simplest for local dev);
#    omit it and pass DB_MIGRATE_PASSWORD='…' for a least-privilege migrate role.
#    The script fails fast if you provide neither.
sudo -u postgres DB_NAME=wikantik DB_APP_USER=wikantik \
    DB_APP_PASSWORD='choose-a-real-password' \
    bin/db/install-fresh.sh --no-migrate-role

# 2. Build the WAR (also builds the React frontend via npm automatically)
mvn clean install -DskipTests -T 1C

# 3. First deploy. The first run copies .env.example to .env and exits: set
#    POSTGRES_PASSWORD in .env and run it again. It then creates the missing
#    settings files in run/conf, installs the WAR, runs migrate.sh, seeds the
#    admin account and starts the wiki.
bin/deploy-local.sh
# Access at http://localhost:8080/ (React SPA) — first login: admin / admin123 (a new password is required on first login)
```

Stop, start and status: `bin/local-app.sh stop|start|status`. Logs are in `run/logs/`.

## Applying database migrations manually

`deploy-local.sh` and `redeploy.sh` run `migrate.sh` on every deploy; locally,
`bin/local-app.sh migrate` runs it alone. To run migrations by hand against
another host (e.g. production):

```bash
DB_NAME=wikantik DB_APP_USER=wikantik PGHOST=db.example.com PGUSER=postgres \
    PGPASSWORD='…' bin/db/migrate.sh

# Check what has been applied
bin/db/migrate.sh --status
```

