---
type: reference
tags:
- uncategorized
canonical_id: 01KQ0P44VDF3BAZ7T7KC5T0QS6
cluster: databases
title: Relational User Database
summary: 'How Wikantik stores users and groups in PostgreSQL via JNDI: connection
  settings, JDBC user/group databases, schema from migrations, password hashing.'
---
# Using a Relational Database for User Management

This guide explains how Wikantik stores user accounts and groups in a relational database, and what has to be in place for that to work. In Wikantik the relational database is not an option you switch on: it is **PostgreSQL**, it is the only supported user and group store, and the XML user and group files of the JSPWiki era are gone.

## 1. Overview

User profiles, password hashes, roles, wiki groups, database-backed policy grants, API keys and the rest of the application state all live in one PostgreSQL database, reached through a single JNDI `DataSource`. Three properties wire it up, and the defaults in `ini/wikantik.properties` already point at the JDBC implementations:

```properties
wikantik.userdatabase  = com.wikantik.auth.user.JDBCUserDatabase
wikantik.groupdatabase = com.wikantik.auth.authorize.JDBCGroupDatabase
wikantik.datasource    = jdbc/WikiDatabase
```

You only need to set these in `wikantik-custom.properties` if you are replacing an implementation or renaming the JNDI resource. There is no supported deployment without a datasource. MySQL and other databases are not supported: no other JDBC driver ships in any module, and the schema uses PostgreSQL features such as the pgvector extension.

## 2. Prerequisites

- **PostgreSQL 15 or later with the pgvector extension.** Migration V004 runs `CREATE EXTENSION vector`, which succeeds only if the pgvector binaries are installed on the server.
- **Java 25 or later.** Tomcat and the PostgreSQL JDBC driver are inside the WAR; their versions are pinned in the root `pom.xml`.

## 3. Configuration Steps

`bin/db/install-fresh.sh` creates the database, the application role and the full schema. The rest is configuration by environment variable; for a full walkthrough see [Developing with PostgreSQL](DevelopingWithPostgresql).

### Step 1: JDBC driver

Nothing to install: the driver is inside the WAR.

### Step 2: Tell the wiki which database

The wiki builds the connection pool itself and binds it as `jdbc/WikiDatabase`. It reads these environment variables (on a workstation from `.env`, in the container stack from the `.env` Compose passes on):

| Variable | Default |
|----------|---------|
| `POSTGRES_HOST` | `db` (the compose service); `localhost` with the workstation scripts |
| `POSTGRES_PORT` | `5432` |
| `POSTGRES_DB` | `wikantik` |
| `POSTGRES_USER` | `wikantik` |
| `POSTGRES_PASSWORD` | empty |
| `POSTGRES_POOL_MAX_TOTAL` | `90` |
| `POSTGRES_POOL_MAX_IDLE` | `30` |

The pool is kept just under PostgreSQL's default `max_connections` of 100, and a request waits at most 5 seconds for a connection. The role needs to be allowed `POSTGRES_POOL_MAX_TOTAL` connections.

### Step 3: Wikantik properties

Nothing is required: the defaults shown in the overview apply. If you need an override, put `wikantik-custom.properties` in the settings folder passed to `bin/wikantik-run.sh` (`run/conf/` on a workstation; the container entrypoint writes its own).

### Step 4: Create the schema with migrations

Do not create the tables by hand. The numbered files in `bin/db/migrations/` (`V001` onward) are the only schema definition, and `bin/db/migrate.sh` applies the pending ones and records them in `schema_migrations`. `bin/db/install-fresh.sh` does this for a new database, `bin/deploy-local.sh` and `bin/redeploy.sh` run it on every deploy, and the Docker entrypoint runs it before the wiki starts. Hand-written DDL would leave the ledger out of step and make the next migration fail. See [Developing with PostgreSQL](DevelopingWithPostgresql) for the surrounding setup.

## 4. What the Schema Contains

The user and group tables come from `V002__core_users_groups.sql`, with later columns added by V039 and V042.

| Table | Columns and notes |
|-------|-------------------|
| `users` | `login_name` (primary key), `uid`, `email`, `full_name`, `password`, `wiki_name` (unique, V015), `created`, `modified`, `lock_expiry`, `bio`, `attributes` (Base64-serialized custom profile attributes), `password_must_change` (V039), `last_login` (V042). SSO-provisioned accounts have a `NULL` password. |
| `roles` | `login_name`, `role` — one row per login and role, with no foreign key to `users`; the application keeps the two consistent. |
| `groups` | `name` (primary key), `creator`, `created`, `modifier`, `modified`. |
| `group_members` | `name`, `member`, with a composite primary key on `(name, member)`. |

A fresh database is seeded with an `admin` account in the built-in `Admin` group. Its password is flagged `password_must_change`, so the first login forces a new password. Note that `/admin/*` access requires membership of the `Admin` **group**; an account that only has a row in `roles` can authenticate but is refused admin pages with a 403.

## 5. Password Hashing

New and re-hashed passwords are stored as bcrypt with a `{bcrypt}` prefix. Legacy salted SHA-256 (`{SHA-256}`) hashes still verify and are re-hashed to bcrypt on the owner's next successful login. The SHA-1 formats `{SHA}` and `{SSHA}` were removed in 2.4.24 and never verify, so an account still holding one has to reset its password.

## 6. Verifying the Wiring

On startup the log confirms both databases bound to the DataSource:

```bash
grep -E "JDBC(User|Group)Database" run/logs/wikantik.out run/logs/wikantik.log
# JDBCUserDatabase initialized from JNDI DataSource: jdbc/WikiDatabase
# JDBCGroupDatabase initialized from JNDI DataSource: jdbc/WikiDatabase
```

Users, groups, roles and policy grants are then managed from the admin panel (`/admin/users`, `/admin/security`) or provisioned by an identity provider over SCIM (`/scim/v2/*`).
