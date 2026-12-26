# Stage 1: JDK 25 runtime: everything but the application
#
# First in the file on purpose: the legacy builder (no buildx) builds every stage before the target, so
# `--target runtime` builds only this one. bin/run-tests.sh --all does that and adds the WAR its unit
# phase already installed (docker/Dockerfile.prebuilt-war) instead of compiling it again in the build stage.
#
# Tomcat is not here: it comes inside the WAR (Spring Boot's embedded Tomcat, <tomcat.version> in the root pom).
# The JDK rather than the JRE, because the runbooks take thread dumps in production with `docker exec ... jcmd`.
FROM eclipse-temurin:25-jdk AS runtime

# The wiki records profiles (jdk.jfr) and searches vectors (jdk.incubator.vector): an image without them would only
# fail when somebody uses those.
RUN java --list-modules > /tmp/modules && grep -q '^jdk\.jfr@' /tmp/modules \
    && grep -q '^jdk\.incubator\.vector@' /tmp/modules && rm /tmp/modules

# Ubuntu publishes fixes more often than the base image is rebuilt, hence the upgrade. A cached layer keeps the packages
# of the day it was built: use `bin/container.sh build --no-cache` for the newest. pebble is a service manager in
# Ubuntu's base image that nothing here runs; it only brings its own Go library to patch.
RUN apt-get update && apt-get upgrade -y \
    && apt-get install -y --no-install-recommends curl unzip postgresql-client \
    && rm -f /usr/bin/pebble \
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

# Create Wikantik directories
RUN mkdir -p /var/wikantik/pages /var/wikantik/work /var/wikantik/logs

WORKDIR /opt/wikantik

# The settings folder, first on the wiki's class path. The entrypoint writes wikantik-custom.properties and
# wikantik-mcp.properties beside this file. ECS JSON on stdout, for log aggregators (Loki).
COPY docker/config/log4j2-docker.xml conf/log4j2.xml

COPY bin/wikantik-run.sh wikantik-run.sh
RUN chmod +x wikantik-run.sh

# Copy entrypoint
COPY docker/entrypoint.sh /entrypoint.sh
RUN chmod +x /entrypoint.sh

# Replica overlay: appended to wikantik-custom.properties only when WIKANTIK_REPLICA=true (blue/green stage E).
COPY docker/config/replica.properties /opt/wikantik/replica.properties

# Database migrations bundled with the image so the entrypoint can run
# them before the wiki starts. Same migrate.sh + migrations/ used by the
# bare-metal install and CI — single source of truth.
COPY bin/db/ /opt/wikantik/db/
RUN chmod +x /opt/wikantik/db/migrate.sh

# Copy default page content
COPY docs/wikantik-pages/ /var/wikantik/pages/

ENV CATALINA_OPTS="-Djava.security.egd=file:/dev/./urandom -XX:MaxRAMPercentage=70.0 -XX:+ExitOnOutOfMemoryError --add-modules=jdk.incubator.vector"
ENV LANG=en_US.UTF-8

EXPOSE 8080

ENTRYPOINT ["/entrypoint.sh"]
CMD ["/opt/wikantik/wikantik-run.sh", "/opt/wikantik/app", "/opt/wikantik/conf"]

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
RUN mvn -B clean package -pl wikantik-war -am -DskipTests

# Unpack the WAR here, in the build stage, so no WAR is kept in an image layer. Libraries go to their own folder and so to
# their own layer: a release that changes only the wiki's code then pushes and pulls a few MB. The "java -jar" launcher
# is left out, because the wiki would serve its classes as files.
RUN sh docker/unpack-war.sh wikantik-war/target/Wikantik.war /out

# Stage 3: the image: the runtime plus the application. docker/Dockerfile.prebuilt-war adds the same to
# `--target runtime` from a WAR built outside Docker; keep its COPY lines in step with these.
FROM runtime
# Inherited from runtime already; stated per stage so every stage carries it (bin/tests/test-prune-releases.sh).
LABEL org.opencontainers.image.source="https://github.com/jakefearsd/wikantik"

COPY --from=build /out/libs/ app/
COPY --from=build /out/app/ app/
