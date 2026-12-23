---
cluster: databases
date: '2026-04-30'
status: active
canonical_id: 01KQ0P44PMEYZGGZCXDSXGA3XR
summary: Using PostgreSQL as the Wikantik backend — schema, connection settings, connection
  pool, production hardening, backup, and troubleshooting.
title: Developing with PostgreSQL
tags:
- postgresql
- database
- setup
- development
type: article
---
# Developing with PostgreSQL

This document is a step-by-step guide to setting up and administering PostgreSQL as Wikantik's database. PostgreSQL is the only database Wikantik supports. It covers development setup, testing, validation, and production deployment. For the shortest path on a developer machine, use `bin/db/install-fresh.sh` and `bin/deploy-local.sh`; the sections below explain what those scripts do. See also [PostgreSQL Local Deployment](PostgreSQLLocalDeployment) for an end-to-end fresh install and [Wikantik on Docker](WikantikOnDocker) for the container stack, which bundles its own PostgreSQL.

## Table of Contents

1. [Overview](#1-overview)
2. [Prerequisites](#2-prerequisites)
3. [PostgreSQL Server Setup](#3-postgresql-server-setup)
4. [Database Schema Creation](#4-database-schema-creation)
5. [JDBC Driver](#5-jdbc-driver)
6. [Database Connection Settings](#6-database-connection-settings)
7. [Wikantik Configuration](#7-wikantik-configuration)
8. [Testing the Configuration](#8-testing-the-configuration)
9. [Validation Procedures](#9-validation-procedures)
10. [Production Deployment](#10-production-deployment)
11. [Troubleshooting](#11-troubleshooting)
12. [Appendix: Password Hashing](#appendix-password-hashing)

---

## 1. Overview

### What This Document Covers

Wikantik is PostgreSQL-only. The XML user and group files that older JSPWiki-derived versions defaulted to have been removed; there is no file-based alternative, and no other database driver ships in any module. Everything that is not page text lives in one PostgreSQL database, reached through one JNDI DataSource, `jdbc/WikiDatabase`: user profiles and password hashes, roles and wiki groups, database-backed policy grants (`policy_grants`), API keys, the Knowledge Graph and its pgvector embeddings, the Page Graph structural index, the audit log, and the `schema_migrations` ledger. Page text and attachments stay on the filesystem (`VersioningFileProvider`, `wikantik.fileSystemProvider.pageDir`).

This guide uses the user and group tables (`users`, `roles`, `groups`, `group_members`) as its worked example, because they are what the login and group-management checks in sections 8 and 9 exercise. The same server, role, driver, and DataSource serve every other subsystem.

### Architecture

```
┌─────────────────────────────────────────────────────────────────┐
│                         Wikantik                                 │
├─────────────────────────────────────────────────────────────────┤
│   JDBCUserDatabase              JDBCGroupDatabase               │
│         │                              │                        │
│         └──────────┬───────────────────┘                        │
│                    │                                            │
│              JNDI Lookup                                        │
│        (java:comp/env/jdbc/WikiDatabase)                        │
└────────────────────┼────────────────────────────────────────────┘
                     │
┌────────────────────┼────────────────────────────────────────────┐
│                    ▼                                            │
│         Wikantik connection pool                                │
│           (jdbc/WikiDatabase)                                   │
└────────────────────┼────────────────────────────────────────────┘
                     │
┌────────────────────┼────────────────────────────────────────────┐
│                    ▼                                            │
│              PostgreSQL Server                                  │
│    ┌─────────┬─────────┬────────────────┬──────────────┐       │
│    │  users  │  roles  │    groups      │ group_members│       │
│    └─────────┴─────────┴────────────────┴──────────────┘       │
└─────────────────────────────────────────────────────────────────┘
```

The diagram shows only the user and group repositories. Every other repository (policy grants, API keys, Knowledge Graph, and so on) shares the same DataSource.

### Key Implementation Details

From the source code (`JDBCUserDatabase.java` and `JDBCGroupDatabase.java`):

- **JNDI Lookup**: Wikantik uses JNDI to look up DataSources, not direct JDBC connections
- **Password Hashing**: Passwords are stored as bcrypt (`{bcrypt}`); legacy salted SHA-256 (`{SHA-256}`) hashes remain verifiable and transparently migrate to bcrypt on next login. Salted SHA-1 (`{SSHA}`) is no longer supported.
- **Transaction Support**: Automatic detection and use of database transactions
- **Prepared Statements**: All SQL uses prepared statements (immune to SQL injection)
- **User Attributes**: Custom attributes are serialized as Base64-encoded Java objects

---

## 2. Prerequisites

### Software Requirements

| Component | Minimum Version | Notes |
|-----------|----------------|-------|
| PostgreSQL | 15 | Production runs 18; the container stack uses `pgvector/pgvector:pg18` |
| pgvector extension | 0.5 | Required: migration V004 runs `CREATE EXTENSION vector` and V032 builds an HNSW index (HNSW needs pgvector 0.5+). Install the OS package before running the migrations |
| Java JDK | 25 | `jdk.version` in the root `pom.xml`; the build enforcer fails on an older JDK, and `bin/local-app.sh` (used by `bin/deploy-local.sh` and `bin/redeploy.sh`) refuses to start the wiki on one |
| Apache Tomcat, PostgreSQL JDBC driver | none to install | Both are inside the WAR; versions are pinned in the root `pom.xml` |
| Maven / Node.js | 3.9+ / 20.19+ | Only to build the WAR from source (the WAR build runs `npm install` and `vite build`) |

### Required Knowledge

- Basic PostgreSQL administration (creating databases, users, grants)
- Environment variables
- Wikantik properties configuration

---

## 3. PostgreSQL Server Setup

### 3.1 Install PostgreSQL

**Ubuntu/Debian:**
```bash
sudo apt update
sudo apt install postgresql postgresql-contrib
sudo systemctl enable postgresql
sudo systemctl start postgresql
```

**RHEL/CentOS/Fedora:**
```bash
sudo dnf install postgresql-server postgresql-contrib
sudo postgresql-setup --initdb
sudo systemctl enable postgresql
sudo systemctl start postgresql
```

**macOS (Homebrew):**
```bash
brew install postgresql@15
brew services start postgresql@15
```

**Install pgvector** (the migrations fail without it). On Debian or Ubuntu with PostgreSQL 16:

```bash
sudo apt install -y postgresql-16-pgvector
sudo systemctl restart postgresql

# Verify: you should see a `vector` row
sudo -u postgres psql -c "SELECT name, default_version FROM pg_available_extensions WHERE name='vector';"
```

### 3.2 Create the Wikantik Database

`bin/db/install-fresh.sh` (section 4.1) performs this step and 3.3 for you. Do them by hand only if you want to customize the result.

Connect to PostgreSQL as the superuser:

```bash
sudo -u postgres psql
```

Create the database:

```sql
-- Create the database
CREATE DATABASE wikantik
    WITH
    ENCODING = 'UTF8'
    LC_COLLATE = 'en_US.UTF-8'
    LC_CTYPE = 'en_US.UTF-8'
    TEMPLATE = template0;

-- Verify creation
\l wikantik
```

### 3.3 Create the Application User

Create a dedicated database user for Wikantik. The project uses `wikantik` for the role and for the database (`POSTGRES_USER` and `POSTGRES_DB` in `.env`):

```sql
-- Create the user with a strong password
CREATE USER wikantik WITH
    ENCRYPTED PASSWORD 'your_secure_password_here'
    NOSUPERUSER
    NOCREATEDB
    NOCREATEROLE;

-- Grant connection privileges
GRANT CONNECT ON DATABASE wikantik TO wikantik;

-- Connect to the wikantik database
\c wikantik

-- Grant schema usage
GRANT USAGE ON SCHEMA public TO wikantik;
```

**Important:** The application role never creates tables. The migrations run as a superuser (`--no-migrate-role`) or as the dedicated `migrate` role, and each migration grants DML on the tables it creates to the application role (the `:app_user` psql variable). The application role therefore needs only `CONNECT` and `USAGE`; do not grant it `CREATE` on the `public` schema, which PostgreSQL 15+ no longer grants to every user by default.

**Security Note:** In production, use a strong, randomly generated password. Consider using a password manager or secrets management system.

### 3.4 Configure PostgreSQL Authentication

Edit `pg_hba.conf` to allow the wikantik user to connect:

```bash
# Find the pg_hba.conf location
sudo -u postgres psql -c "SHOW hba_file;"
```

Add the following line (adjust for your network):

```
# TYPE  DATABASE    USER      ADDRESS         METHOD
host    wikantik    wikantik  127.0.0.1/32    scram-sha-256
host    wikantik    wikantik  ::1/128         scram-sha-256
```

Reload PostgreSQL configuration:

```bash
sudo systemctl reload postgresql
```

---

## 4. Database Schema Creation

### 4.1 Apply the migrations

Wikantik's schema is defined **only** by the numbered, idempotent migrations in
`bin/db/migrations/V*.sql` (the legacy `postgresql*.ddl` snapshot files were retired on
2026-08-22). You never hand-write `CREATE TABLE` — not for production, not for a local
database, and not in a test (the unit-test fixture `PostgresTestDb` applies these very same
files to a throwaway container).

For a fresh local database, one command creates the database, the application role and the
whole schema, and seeds the initial `admin` account (V002, flagged `password_must_change` by V039):

```bash
# Idempotent — safe to re-run. DB_APP_USER/DB_APP_PASSWORD must match POSTGRES_USER/
# POSTGRES_PASSWORD in .env, or the application cannot connect.
sudo -u postgres DB_NAME=wikantik DB_APP_USER=wikantik \
    DB_APP_PASSWORD='choose-a-real-password' \
    bin/db/install-fresh.sh --no-migrate-role
```

`--no-migrate-role` runs the migrations as the superuser, which is the simplest local setup;
omit it and pass `DB_MIGRATE_PASSWORD='…'` for a least-privilege migrate role. Grants to the
application role are part of every migration (the `:app_user` psql variable), so there is no
separate "grant permissions" step.

To bring an existing database forward (pending migrations only), or to see what has been
applied:

```bash
DB_NAME=wikantik DB_APP_USER=wikantik PGUSER=postgres PGPASSWORD='…' bin/db/migrate.sh
bin/db/migrate.sh --status
```

`bin/deploy-local.sh` and `bin/redeploy.sh` both run `migrate.sh` for you on every deploy.

**Adding a schema change** means adding the next `V<NNN>__description.sql` — see
`bin/db/migrations/README.md` for the convention (idempotent DDL, `:app_user` for grants,
never edit a migration that has been applied in production).

### 4.2 Verify Schema

Verify the tables were created correctly:

```sql
-- List all tables
\dt

-- Describe the users table
\d users

-- Verify the admin user
SELECT login_name, full_name, email, wiki_name FROM users;

-- Verify roles
SELECT * FROM roles;

-- Verify groups
SELECT * FROM groups;
SELECT * FROM group_members;
```

---

## 5. JDBC Driver

There is nothing to install: the PostgreSQL JDBC driver is inside the WAR (`WEB-INF/lib`), at the version `<postgresql-jdbc.version>` pins in the root `pom.xml`. Every unit and integration test runs against the same version.

---

## 6. Database Connection Settings

### 6.1 Environment variables

The wiki builds its own connection pool from environment variables and binds it under the JNDI name `jdbc/WikiDatabase` (`com.wikantik.boot.WikiDatabase`). There is no context file to write.

| Variable | Default | Meaning |
|----------|---------|---------|
| `POSTGRES_HOST` | `db` (the compose service); `localhost` with the workstation scripts | Database host |
| `POSTGRES_PORT` | `5432` | Database port |
| `POSTGRES_DB` | `wikantik` | Database name |
| `POSTGRES_USER` | `wikantik` | Application role |
| `POSTGRES_PASSWORD` | empty | Its password |
| `POSTGRES_POOL_MAX_TOTAL` | `90` | Most connections the pool opens |
| `POSTGRES_POOL_MAX_IDLE` | `30` | Most idle connections it keeps |
| `POSTGRES_URL_OPTIONS` | empty | Driver options as `name=value`, joined with `&`, such as `sslmode=verify-full` |

On a workstation put them in the gitignored `.env` at the repository root; `bin/deploy-local.sh`, `bin/redeploy.sh` and `bin/local-app.sh` read it. `bin/deploy-local.sh` refuses to run while `POSTGRES_PASSWORD` is unset or still the `CHANGEME` placeholder from `.env.example`. In the container stack Compose passes the same `.env` to the `wikantik` service.

The PostgreSQL role needs to be allowed as many connections as the pool opens (`POSTGRES_POOL_MAX_TOTAL`).

### 6.2 Connection pool settings

The pool is Apache Commons DBCP2 as bundled with Tomcat. Only the two sizes are configurable.

| Setting | Value |
|---------|-------|
| `maxTotal` | `POSTGRES_POOL_MAX_TOTAL` (90, just under PostgreSQL's default `max_connections` of 100) |
| `maxIdle` | `POSTGRES_POOL_MAX_IDLE` (30) |
| `maxWaitMillis` | 5000 (a request fails fast instead of parking a worker thread when the pool is exhausted) |
| `validationQuery` | `SELECT 1` |
| `testOnBorrow` | `false` |
| `testWhileIdle` | `true` |
| `timeBetweenEvictionRunsMillis` | 30000 |
| `connectionProperties` | `connectTimeout=10;socketTimeout=300;tcpKeepAlive=true` |

The reasoning behind the values is in [Wikantik Operations](WikantikOperations) (section 1.5, "Performance & concurrency tuning").

---

## 7. Wikantik Configuration

### 7.1 Configure wikantik-custom.properties

Wikantik reads `wikantik-custom.properties` from the classpath. Put it in the settings folder that you pass to `bin/wikantik-run.sh`; that folder comes before the application on the classpath. On a workstation it is `run/conf/`, where `bin/deploy-local.sh` creates the file from `wikantik-war/src/main/config/local/wikantik-custom.properties.template`. In the container it is `/opt/wikantik/conf/`, and the entrypoint writes the file on every start.

The JDBC user and group databases are the shipped defaults in the bundled `ini/wikantik.properties` (`wikantik-main/src/main/resources/ini/wikantik.properties`), so you only set the keys below to override them. All property names are `wikantik.*`; the old `jspwiki.userdatabase` and `jspwiki.groupdatabase` names are not read by anything.

```properties
# ============================================================================
# Wikantik JDBC User/Group Database Configuration (these are the defaults)
# ============================================================================

wikantik.userdatabase  = com.wikantik.auth.user.JDBCUserDatabase
wikantik.groupdatabase = com.wikantik.auth.authorize.JDBCGroupDatabase

# ============================================================================
# JNDI DataSource Name
# The name the wiki binds its pool under; leave it as it is
# ============================================================================
wikantik.datasource = jdbc/WikiDatabase
```

`wikantik.datasource` is required: user accounts, groups, database-backed policy grants and API keys have no other storage path, and there is no supported no-datasource mode.

## 8. Testing the Configuration

### 8.1 Development Build and Deploy

Build Wikantik and run it from your checkout:

```bash
# Build the WAR (skip tests for quick iteration). Use -DskipTests, NOT
# -Dmaven.test.skip: the latter skips building wikantik-main's test-jar,
# which other modules need, and breaks a full-reactor build.
mvn clean install -DskipTests -T 1C

# First time: creates run/ and the settings files, installs the WAR, applies
# migrations, seeds the admin account and starts the wiki.
# It also starts a CPU embeddings container through Docker (the first run downloads a
# ~600 MB model) unless .env sets WIKANTIK_LOCAL_EMBEDDINGS=false.
bin/deploy-local.sh

# Every later code change: stop, install the WAR, apply pending migrations, start
bin/redeploy.sh

# Tail the console output
tail -f run/logs/wikantik.out
```

The application log is `run/logs/wikantik.log`.

To run the wiki without these scripts, give `bin/wikantik-run.sh` the WAR (or the unpacked WAR) and your settings folder, with the `POSTGRES_*` variables set: `bin/wikantik-run.sh Wikantik.war /etc/wikantik`. It does not apply migrations; run `bin/db/migrate.sh` first. Deploying the WAR into a Tomcat of your own is not supported.

### 8.2 Verify Database Connectivity

Check the logs for successful JDBC initialization:

```bash
grep -E "(JDBCUserDatabase|JDBCGroupDatabase)" run/logs/wikantik.out run/logs/wikantik.log
```

Expected output:
```
JDBCUserDatabase initialized from JNDI DataSource: jdbc/WikiDatabase
JDBCUserDatabase supports transactions. Good; we will use them.
JDBCGroupDatabase initialized from JNDI DataSource: jdbc/WikiDatabase
JDBCGroupDatabase supports transactions. Good; we will use them.
```

### 8.3 Test Login

1. Open http://localhost:8080/ (the wiki is the ROOT context; there is no `/Wikantik` prefix)
2. Click "Login"
3. Enter the seeded credentials:
   - Username: `admin`
   - Password: `admin123`
4. You are required to choose a new password on first login (migration V039 sets `password_must_change`). Change it before exposing the deployment to anyone.
5. Verify successful login

### 8.4 Test User Creation

Wikantik has no self-registration screen; accounts are created by an administrator, by SCIM provisioning, or by SSO auto-provisioning.

1. Log in as admin
2. Open `/admin/users` and create a user
3. Verify the new user appears in the database:

```sql
SELECT login_name, full_name, email, created FROM users ORDER BY created DESC LIMIT 5;
```

### 8.5 Test Group Management

1. Log in as admin
2. Open `/admin/security` and use the Groups section
3. Create a new group
4. Add members
5. Verify in database:

```sql
SELECT g.name, g.creator, gm.member
FROM groups g
LEFT JOIN group_members gm ON g.name = gm.name
ORDER BY g.name;
```

---

## 9. Validation Procedures

### 9.1 Database Connection Validation

Create a simple test script to validate connectivity:

```bash
#!/bin/bash
# test_postgres_connection.sh

echo "Testing PostgreSQL connection..."
psql -h localhost -U wikantik -d wikantik -c "SELECT 1 as connection_test;"

echo ""
echo "Checking table structure..."
psql -h localhost -U wikantik -d wikantik -c "\dt"

echo ""
echo "Checking user count..."
psql -h localhost -U wikantik -d wikantik -c "SELECT COUNT(*) as user_count FROM users;"

echo ""
echo "Checking group count..."
psql -h localhost -U wikantik -d wikantik -c "SELECT COUNT(*) as group_count FROM groups;"
```

### 9.2 Application Health Check

Create a SQL script to validate the database state:

```sql
-- health_check.sql
-- Run this periodically to validate database health

-- Check table existence
SELECT
    table_name,
    CASE WHEN table_name IS NOT NULL THEN 'EXISTS' ELSE 'MISSING' END as status
FROM information_schema.tables
WHERE table_schema = 'public'
AND table_name IN ('users', 'roles', 'groups', 'group_members');

-- Check for orphaned roles (roles without users)
SELECT r.login_name, r.role
FROM roles r
LEFT JOIN users u ON r.login_name = u.login_name
WHERE u.login_name IS NULL;

-- Check for orphaned group members
SELECT gm.name, gm.member
FROM group_members gm
LEFT JOIN groups g ON gm.name = g.name
WHERE g.name IS NULL;

-- Check for users without roles
SELECT u.login_name
FROM users u
LEFT JOIN roles r ON u.login_name = r.login_name
WHERE r.login_name IS NULL;

-- Recent user activity
SELECT login_name, modified
FROM users
WHERE modified > CURRENT_TIMESTAMP - INTERVAL '7 days'
ORDER BY modified DESC;
```

The running application also reports engine, database and search-index health at `/api/health`, which answers only to loopback and private-network clients.

### 9.3 Unit Test Execution

Run the JDBC-related unit tests. They run against a real pgvector container (`PostgresTestDb`, started through Docker) with every migration applied, so Docker must be running; without it they skip locally with a visible reason.

```bash
# Run JDBCUserDatabase tests
mvn test -Dtest=JDBCUserDatabaseTest -pl wikantik-main

# Run JDBCGroupDatabase tests
mvn test -Dtest=JDBCGroupDatabaseTest -pl wikantik-main
```

---

## 10. Production Deployment

### 10.1 Security Hardening

**Database Security:**

```sql
-- Use a strong, unique password
ALTER USER wikantik WITH PASSWORD 'use_a_very_strong_password_here_min_32_chars';

-- Limit connection privileges
REVOKE ALL ON DATABASE wikantik FROM PUBLIC;
GRANT CONNECT ON DATABASE wikantik TO wikantik;

-- Limit schema privileges
REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO wikantik;
```

Do not hand-grant table privileges. Every migration grants DML on the tables it creates to the application role, and the application uses far more tables than `users`, `roles`, `groups` and `group_members` (policy grants, API keys, the Knowledge Graph, the audit log, and so on). A table-by-table `GRANT` list copied from an old guide would leave newer tables inaccessible.

Run schema changes as a dedicated `migrate` role rather than the application role: pass `DB_MIGRATE_PASSWORD` to `bin/db/install-fresh.sh` (see [Wikantik Database Migrations](WikantikDatabaseMigrations)).

**Network Security:**

```bash
# pg_hba.conf - Production settings
# Only allow connections from application server
host    wikantik    wikantik  10.0.0.5/32    scram-sha-256

# Or use SSL
hostssl wikantik    wikantik  10.0.0.5/32    scram-sha-256 clientcert=verify-ca
```

**SSL/TLS Configuration:**

By default the driver encrypts the connection when the server offers TLS and does not verify the server certificate. To verify it, set `POSTGRES_URL_OPTIONS`, for example `sslmode=verify-full&sslrootcert=/etc/wikantik/db-ca.crt` (in quotes in a shell or `.env`, because of the `&`). Require TLS on the server side with `hostssl` entries in `pg_hba.conf`.

### 10.2 Connection Pool Tuning

The shipped pool (section 6.2) is already sized for production: 90 connections sit just under PostgreSQL's default `max_connections` of 100, and a request waits at most 5 seconds for one. If you raise `POSTGRES_POOL_MAX_TOTAL`, raise PostgreSQL's `max_connections` with it.

Do not turn the pool's auto-commit off. Wikantik's single-statement writes (`Jdbc.update`) rely on it; only `Jdbc.inTransaction` turns auto-commit off and commits explicitly.

### 10.3 Backup and Recovery

The database holds users, groups, policy grants, API keys, the Knowledge Graph and the structural index, but **page text and attachments are files** on the filesystem. A backup must capture both: the database dump below and the page directory (`wikantik.fileSystemProvider.pageDir`). The container stack runs this as a backup sidecar with tiered retention, checksums and a restore script; see [Wikantik on Docker](WikantikOnDocker) and [Wikantik Backup and Recovery](WikantikBackupAndRecovery).

**Daily Backup Script:**

```bash
#!/bin/bash
# backup_wikantik_db.sh

BACKUP_DIR="/var/backups/postgresql"
DATE=$(date +%Y%m%d_%H%M%S)
BACKUP_FILE="${BACKUP_DIR}/wikantik_${DATE}.sql.gz"

# Create backup directory if needed
mkdir -p "${BACKUP_DIR}"

# Dump and compress
pg_dump -h localhost -U wikantik -d wikantik | gzip > "${BACKUP_FILE}"

# Keep only last 30 days of backups
find "${BACKUP_DIR}" -name "wikantik_*.sql.gz" -mtime +30 -delete

echo "Backup completed: ${BACKUP_FILE}"
```

**Restore Procedure:**

Restore into an empty database, as a PostgreSQL superuser (the dump re-creates the `vector` extension, which needs one). The `wikantik` application role must already exist, because the dump carries its ownership and grants.

```bash
# Stop Wikantik first
bin/local-app.sh stop                # or: stop your service or container

# Recreate an empty database (this destroys the current contents)
sudo -u postgres dropdb wikantik
sudo -u postgres createdb wikantik

# Restore from backup
gunzip -c /var/backups/postgresql/wikantik_20250101_120000.sql.gz \
    | sudo -u postgres psql -v ON_ERROR_STOP=1 -d wikantik

# If the dump predates the deployed version, apply newer migrations first:
#   DB_NAME=wikantik DB_APP_USER=wikantik PGUSER=postgres bin/db/migrate.sh
# Start Wikantik
bin/local-app.sh start               # or: start your service or container
```

### 10.4 Monitoring

**PostgreSQL Queries for Monitoring:**

```sql
-- Active connections
SELECT count(*) FROM pg_stat_activity WHERE datname = 'wikantik';

-- Connection state breakdown
SELECT state, count(*)
FROM pg_stat_activity
WHERE datname = 'wikantik'
GROUP BY state;

-- Table sizes
SELECT
    relname as table_name,
    pg_size_pretty(pg_total_relation_size(relid)) as total_size,
    pg_size_pretty(pg_relation_size(relid)) as data_size
FROM pg_catalog.pg_statio_user_tables
WHERE schemaname = 'public'
ORDER BY pg_total_relation_size(relid) DESC;

-- Index usage
SELECT
    indexrelname as index_name,
    idx_scan as index_scans,
    idx_tup_read as tuples_read,
    idx_tup_fetch as tuples_fetched
FROM pg_stat_user_indexes
WHERE schemaname = 'public';
```

Metrics scraping uses the `wikantik_exporter` role created by migration V031.

---

## 11. Troubleshooting

### 11.1 Common Errors

**Error: DataSource not found**
```
javax.naming.NameNotFoundException: Name [jdbc/WikiDatabase] is not bound
```

**Solution:**
- Check that `wikantik.datasource` is `jdbc/WikiDatabase`, the name the wiki binds its pool under
- Check that the wiki was started by `bin/wikantik-run.sh` (or `java -jar Wikantik.war`), not inside another servlet container

**Error: Driver not found**
```
java.sql.SQLException: No suitable driver found for jdbc:postgresql://
```

**Solution:**
- The driver is inside the WAR: check that `WEB-INF/lib` of the application holds a `postgresql-*.jar`; if it does not, rebuild or download the WAR again

**Error: Authentication failed**
```
FATAL: password authentication failed for user "wikantik"
```

**Solution:**
- Verify `POSTGRES_USER` and `POSTGRES_PASSWORD` (`.env` or the service environment), then restart the wiki
- Check pg_hba.conf allows the connection
- Verify the user exists: `\du wikantik`

**Error: Connection refused**
```
java.net.ConnectException: Connection refused
```

**Solution:**
- Verify PostgreSQL is running: `systemctl status postgresql`
- Check PostgreSQL is listening: `ss -tlnp | grep 5432`
- Verify postgresql.conf has `listen_addresses = '*'` if the database is on another host

**Error: extension "vector" is not available** (during the migrations)

**Solution:**
- Install the pgvector package for your PostgreSQL version (section 3.1) and restart PostgreSQL

### 11.2 Debug Logging

Enable JDBC debug logging in `run/conf/log4j2.xml` (it is honored once `wikantik.use.external.logconfig = true`; see [Logging Configuration](LoggingConfig)):

```xml
<Logger name="com.wikantik.auth.user.JDBCUserDatabase" level="DEBUG"/>
<Logger name="com.wikantik.auth.authorize.JDBCGroupDatabase" level="DEBUG"/>
<Logger name="org.apache.tomcat.dbcp" level="DEBUG"/>
```

### 11.3 Database Diagnostics

```sql
-- Check for locks
SELECT
    pg_stat_activity.pid,
    pg_class.relname,
    pg_locks.transactionid,
    pg_locks.mode,
    pg_locks.granted
FROM pg_locks
JOIN pg_class ON pg_locks.relation = pg_class.oid
JOIN pg_stat_activity ON pg_locks.pid = pg_stat_activity.pid
WHERE pg_stat_activity.datname = 'wikantik';

-- Check for long-running queries
SELECT
    pid,
    now() - pg_stat_activity.query_start AS duration,
    query,
    state
FROM pg_stat_activity
WHERE datname = 'wikantik'
AND state != 'idle'
AND now() - pg_stat_activity.query_start > interval '5 seconds';
```

---

## Appendix: Password Hashing

### A.1 Password Format

Wikantik stores passwords as bcrypt, with one legacy RFC 2307-compliant salted
format retained for verification only:

- **{bcrypt}**: bcrypt (current default for new and re-hashed passwords)
- **{SHA-256}**: Salted SHA-256 (legacy; transparently re-hashed to bcrypt on next login)

Salted SHA-1 (`{SSHA}`) and unsalted SHA-1 (`{SHA}`) are no longer supported — a
stored value in either format never verifies.

Format: `{bcrypt}` followed by a standard `$2a$` bcrypt string, or `{SHA-256}Base64(hash + salt)`.

### A.2 Generating Password Hashes

Use the `CryptoUtil` command-line tool. It needs the bcrypt libraries on its classpath, which the unpacked WAR carries in `WEB-INF/lib`; running it from `wikantik-util/target/classes` alone fails with `NoClassDefFoundError`.

```bash
# Build and deploy first (see section 8.1), then, from the repository root:
LIB='run/Wikantik.war.unpacked/WEB-INF/lib/*'

# Generate a SHA-256 hash (accepted at login and auto-upgraded to bcrypt on first use).
# There is no flag to emit bcrypt directly.
java -cp "$LIB" com.wikantik.util.CryptoUtil --hash "mypassword"

# Verify a password against a hash
java -cp "$LIB" com.wikantik.util.CryptoUtil --verify "mypassword" "{SHA-256}xyz123..."
```

### A.3 Updating a User's Password via SQL

```sql
-- Generate a new hash using CryptoUtil first, then:
UPDATE users
SET password = '{SHA-256}your_generated_hash_here',
    modified = CURRENT_TIMESTAMP
WHERE login_name = 'username';
```

To reset a forgotten local `admin` password back to `admin123`, use the `UPDATE` documented in the header of `bin/db/seed-users.sql`.

---

## Document History

| Version | Date | Author | Changes |
|---------|------|--------|---------|
| 1.0 | 2025-11-30 | Claude | Initial comprehensive PostgreSQL setup guide |
| 1.1 | 2026-04-17 | Claude | Repaired heading/list markup damage; fixed ToC anchors; corrected DB/user naming to wikantik/jspwiki |
| 1.2 | 2026-09-14 | Claude | Schema comes from `bin/db/migrations`; passwords are bcrypt ({SSHA} removed) |
| 1.3 | 2026-10-13 | Claude | JDBC driver 42.7.14 from Maven Central; `bin/deploy-local.sh` installs and upgrades it |
| 1.4 | 2026-10-13 | Claude | Accuracy pass against the code: PostgreSQL-only (XML store removed), Java 25 / Tomcat 11.0.26 / pgvector prerequisites, `wikantik.*` property names and `lib/` location, ROOT.xml and the DBCP2 pool as rendered by `deploy-local.sh`, `-DskipTests` build and `bin/deploy-local.sh` / `bin/redeploy.sh` flow, `admin` / `admin123` with forced change, DB role renamed to `wikantik`, no hand-written table grants, no `defaultAutoCommit=false`, CryptoUtil classpath, backup scope |
| 1.5 | 2026-12-23 | Claude | Tomcat and the JDBC driver are inside the WAR; database settings come from `POSTGRES_*` variables; the workstation wiki runs from `run/` |

---

## References

- Source: `wikantik-main/src/main/java/com/wikantik/auth/user/JDBCUserDatabase.java`
- Source: `wikantik-main/src/main/java/com/wikantik/auth/authorize/JDBCGroupDatabase.java`
- Connection pool: `wikantik-war/src/main/java/com/wikantik/boot/WikiDatabase.java`
- Repository guide: `docs/admin/PostgreSQL.md` (bare-metal PostgreSQL setup, the same flow as this page)
- [Wikantik Database Migrations](WikantikDatabaseMigrations) (migrate role, schema-change convention)
- [Wikantik Operations](WikantikOperations) and [Wikantik Configuration Reference](WikantikConfigurationReference)
- [PostgreSQL Local Deployment](PostgreSQLLocalDeployment), [Wikantik on Docker](WikantikOnDocker), [Logging Configuration](LoggingConfig)
- [PostgreSQL JDBC Driver Documentation](https://jdbc.postgresql.org/documentation/)
- [PostgreSQL Documentation](https://www.postgresql.org/docs/)

---

**Cluster Hub:** [[DatabasePerformanceMonitoringHub|Database Performance Monitoring Hub: Observability, Query Optimization, and Lock Internals]] (`databases`)
