---
date: ''
runbook:
  when_to_use:
  - You have local code changes and want to see them running
  - You are smoke-testing a new feature against the live wiki
  - You need to force a structural-index rebuild against the current page corpus
  inputs:
  - None - assumes the first-time setup (bin/deploy-local.sh) has been completed
  steps:
  - Build the WAR - `mvn clean install -DskipTests -T 1C` (use -DskipTests, never
    -Dmaven.test.skip; run the tests separately with bin/run-tests.sh)
  - Redeploy - `bin/redeploy.sh` (stops the wiki and waits for the process to exit,
    copies wikantik-war/target/Wikantik.war to run/, applies pending DB migrations,
    starts the wiki and waits until /api/health answers)
  - Wait for ready - `until curl -s -o /dev/null -w "%{http_code}" http://localhost:8080/api/health/structural-index
    | grep -q '^200$'; do sleep 2; done`
  pitfalls:
  - Hand-rolling the stop/copy/start cycle instead of using bin/redeploy.sh - it
    skips the wait for the old process to exit and the migration run
  - Building with -Dmaven.test.skip - it skips wikantik-main's test-jar and breaks
    the full-reactor build; use -DskipTests
  - Running with -T 1C and -Pintegration-tests in the same command - IT modules collide
    on fixed ports, see DebuggingFailingIntegrationTests
  - Trusting /api/health as readiness for agent endpoints - the structural index can
    take several seconds longer to rebuild after startup
  - Expecting a change to a git-tracked template under wikantik-war/src/main/config/local/
    to reach an existing install - the settings files in run/conf (wikantik-custom.properties,
    wikantik-mcp.properties, log4j2.xml) are created once and never overwritten by
    deploy-local.sh or redeploy.sh. Edit the file in run/conf by hand (your edit survives
    redeploys), or delete it and re-run bin/deploy-local.sh to create it again
  related_tools:
  - /api/health/structural-index
  references:
  - DebuggingFailingIntegrationTests
  - PlanningAMigrationChange
  - PostgreSQLLocalDeployment
title: Building and Deploying Locally
audience:
- agents
- humans
canonical_id: 01KQ4VGC5PKAFHNV8CBTXRW0HF
cluster: agent-cookbook
type: runbook
tags:
- build
- deploy
- runbook
- agent-context
summary: 'Build the WAR and redeploy the local wiki with bin/redeploy.sh: the
  routine cycle (not first-time setup), then wait for the structural index to be ready.'
---

# Building and Deploying Locally

The canonical redeploy cycle. CLAUDE.md has the longer first-time setup
flow (also walked through in [PostgreSQL Local Deployment](PostgreSQLLocalDeployment));
this page is the routine version that lives in muscle memory.

## When to use this runbook

Every time you want to see your local code change running. Every time.

## Context

The wiki on your workstation runs from the gitignored folder `run/`:
`run/conf` holds your settings, `run/data` the search index and ontology
store, `run/logs` the logs, and `run/Wikantik.war` the installed build.
The WAR carries its own Tomcat, and `bin/wikantik-run.sh` starts it.

`bin/redeploy.sh` is the whole cycle in one command: it stops the wiki and
waits for the process to exit, installs the fresh WAR, applies any pending
database migrations and starts it again. It does not build; run the Maven
step first. To only stop, start or check the wiki, use
`bin/local-app.sh start|stop|restart|status`. The console output is in
`run/logs/wikantik.out`; the previous run's is `wikantik.out.old`.

`bin/deploy-local.sh` is the heavier alternative: it also reads and checks
`.env`, starts the local embeddings container, creates any settings files
that do not exist yet and seeds the admin account. Use it for first-time
setup; otherwise the routine cycle above is faster.

To debug, set `JAVA_OPTS` to a JDWP agent before starting, for example
`JAVA_OPTS=-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=*:5005 bin/local-app.sh restart`.

## Walkthrough

The frontmatter `steps` are the canonical sequence. The readiness
check at the end (step 3) is the difference between "Tomcat is up"
and "the structural index has finished bootstrap" — both matter for
agent-grade endpoints.

## Pitfalls

The frontmatter `pitfalls` capture the recurring traps. The costly one
is believing a template edit has taken effect: the files in `run/conf`
(`wikantik-custom.properties`, `wikantik-mcp.properties`, `log4j2.xml`)
are created once and never overwritten, so a change to a template under
`wikantik-war/src/main/config/local/` does nothing for an existing
install. Edit the file in `run/conf` instead (it survives redeploys), or
delete it and re-run `bin/deploy-local.sh`.
