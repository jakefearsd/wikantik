# Stage 1: Tomcat 11 / JDK 25 runtime: everything but the WAR
#
# First in the file on purpose: the legacy builder (no buildx) builds every stage before the target, so
# `--target runtime` builds only this one. bin/run-tests.sh --all does that and adds the WAR its unit
# phase already installed (docker/Dockerfile.prebuilt-war) instead of compiling it again in the build stage.
# Pinned to the same version as bin/deploy-local.sh's TOMCAT_VERSION so the
# bare-metal and container install paths run on the identical Tomcat patch.
# Bumping this means bumping deploy-local.sh in lockstep.
FROM tomcat:11.0.29-jdk25-temurin AS runtime

RUN apt-get update && apt-get install -y --no-install-recommends curl unzip postgresql-client \
    && rm -rf /var/lib/apt/lists/*

# Marks every Wikantik image, local builds included, so that bin/prune-releases.sh
# can find untagged ones without touching another project's images.
LABEL org.opencontainers.image.source="https://github.com/jakefearsd/wikantik"

# Lease-mode support (blue/green): bin/bluegreen.sh refuses to start a slot from an image
# without this label (or a release version >= 2.8.17).
LABEL com.wikantik.ha.lease-supported="true"

# The version this image says it is. A local build is "dev" (without this label it would inherit the base image's,
# Ubuntu's "26.04"); the release workflow's build labels override it with the release X.Y.Z.
ARG WIKANTIK_VERSION=dev
LABEL org.opencontainers.image.version="${WIKANTIK_VERSION}"

# Remove default webapps
RUN rm -rf ${CATALINA_HOME}/webapps/* ${CATALINA_HOME}/bin/*.bat

# Create Wikantik directories
RUN mkdir -p /var/wikantik/pages /var/wikantik/work /var/wikantik/logs

# PostgreSQL JDBC driver. The WAR declares it `provided`, so this jar is the
# driver production runs. It must equal <postgresql-jdbc.version> in the root
# pom (the version every unit and IT test runs against) and deploy-local.sh's
# JDBC_VERSION; bin/tests/test-entrypoint.sh fails on drift. Fetched from Maven
# Central so it is byte-identical to the artifact the test suites resolve.
ARG POSTGRES_JDBC_VERSION=42.7.14
RUN curl -fsSL -o ${CATALINA_HOME}/lib/postgresql-${POSTGRES_JDBC_VERSION}.jar \
    https://repo1.maven.org/maven2/org/postgresql/postgresql/${POSTGRES_JDBC_VERSION}/postgresql-${POSTGRES_JDBC_VERSION}.jar

# Copy Tomcat configuration.
#
# Three groups of files, with intentionally different relationships to the
# bare-metal install path (bin/deploy-local.sh):
#
# 1. server.xml + log4j2 — legitimately divergent between environments.
#    The container's server.xml is production-hardened (port=-1, xpoweredBy=
#    false, autoDeploy=false, no ErrorReportValve content). The container's
#    log4j2 emits ECS JSON for log aggregators (Loki/Promtail). The
#    bare-metal template prefers dev-friendly defaults: human-readable
#    console + autoDeploy + DEBUG on providers/auth. Both share the
#    Cloudflare RemoteIpValve + custom AccessLogValve customizations —
#    if you change those valves, edit BOTH files.
#
# 2. context.xml — single source of truth at
#    wikantik-war/src/main/config/tomcat/Tomcat-context.xml.template,
#    consumed by both paths. Carries the CookieProcessor sameSiteCookies=
#    lax cookie-hardening (Lax, so the cross-site SSO return to /sso/callback
#    keeps the session) that applies regardless of environment.
#
# 3. catalina.properties — container-specific (jar-scan filter tuning); the
#    bare-metal install uses Tomcat's stock catalina.properties unchanged.
COPY docker/config/server.xml ${CATALINA_HOME}/conf/server.xml
COPY docker/config/catalina.properties ${CATALINA_HOME}/conf/catalina.properties
COPY docker/config/log4j2-docker.xml ${CATALINA_HOME}/lib/log4j2.xml
COPY wikantik-war/src/main/config/tomcat/Tomcat-context.xml.template \
     ${CATALINA_HOME}/conf/context.xml

# Copy entrypoint
COPY docker/entrypoint.sh /entrypoint.sh
RUN chmod +x /entrypoint.sh

# Replica overlay: appended to wikantik-custom.properties only when WIKANTIK_REPLICA=true (blue/green stage E).
COPY docker/config/replica.properties /opt/wikantik/replica.properties

# Database migrations bundled with the image so the entrypoint can run
# them before Tomcat starts. Same migrate.sh + migrations/ used by the
# bare-metal install and CI — single source of truth.
COPY bin/db/ /opt/wikantik/db/
RUN chmod +x /opt/wikantik/db/migrate.sh

# Copy default page content
COPY docs/wikantik-pages/ /var/wikantik/pages/

ENV CATALINA_OPTS="-Djava.security.egd=file:/dev/./urandom -XX:MaxRAMPercentage=70.0 -XX:+ExitOnOutOfMemoryError --add-modules=jdk.incubator.vector"
ENV LANG=en_US.UTF-8

EXPOSE 8080

ENTRYPOINT ["/entrypoint.sh"]
CMD ["catalina.sh", "run"]

# Stage 2: Build WAR with Maven
#
# We deliberately use a single `COPY . .` rather than the older per-module
# pom-copy + dependency:go-offline trick. The reactor module list churns
# (modules added/renamed several times in the last few months) — keeping a
# hard-coded list in this Dockerfile bit-rots silently. Tradeoff: every
# source change invalidates the dependency cache. Still under a minute on
# warm builds.
FROM maven:3.9-eclipse-temurin-25 AS build
# Same label as the runtime stage above: Docker's legacy builder leaves this stage
# behind as an untagged image after every build, and the label lets it be pruned.
LABEL org.opencontainers.image.source="https://github.com/jakefearsd/wikantik"

# wikantik-war's reactor build invokes npm + vite to bundle the React
# frontend into the WAR. The Maven base image has no Node — pull in
# Node 20 LTS (matches CLAUDE.md's "Node.js + npm | 18+" requirement).
RUN curl -fsSL https://deb.nodesource.com/setup_24.x | bash - \
    && apt-get install -y --no-install-recommends nodejs \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /src
COPY . .
RUN mvn -B clean package -pl wikantik-war,wikantik-tomcat-listener -am -DskipTests

# Explode the WAR here, in the build stage, so the runtime stage can COPY the
# exploded tree directly. Copying the ~150 MB WAR into the runtime stage and
# deleting it in a later RUN would leave it in its own image layer forever.
# `jar xf` ships with the JDK, so this needs no extra package in the build image.
RUN mkdir -p /out/ROOT \
    && cd /out/ROOT \
    && jar xf /src/wikantik-war/target/Wikantik.war

# Stage 3: the image: the runtime plus the WAR. docker/Dockerfile.prebuilt-war adds the same two things to
# `--target runtime` from a WAR built outside Docker; keep its two COPY lines in step with these.
FROM runtime
# Inherited from runtime already; stated per stage so every stage carries it (bin/tests/test-prune-releases.sh).
LABEL org.opencontainers.image.source="https://github.com/jakefearsd/wikantik"

# Deploy WAR (exploded in the build stage for faster startup and so no WAR layer is kept)
COPY --from=build /out/ROOT ${CATALINA_HOME}/webapps/ROOT/

# Stop listener: on SIGTERM Tomcat asks the webapp to drain before it stops (blue/green lease mode)
COPY --from=build /src/wikantik-tomcat-listener/target/wikantik-tomcat-listener.jar ${CATALINA_HOME}/lib/
