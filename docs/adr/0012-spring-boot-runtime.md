# Wikantik runs on Spring Boot with embedded Tomcat

**Status:** accepted (2026-12-23). [ADR-0013](0013-services-are-spring-beans.md) replaces "no beans for wiki services".

The owner wants one Java application stack across the Simple Agility products, so that they share one way to build,
configure, start and operate. Pressroom already runs Spring Boot with an embedded Tomcat in one executable WAR. Wikantik
ran as a WAR inside a separately installed Tomcat, set up by `web.xml`, `server.xml` and a context file. Decided
2026-12-23.

Decision, stage 1 of the migration. Spring Boot starts an embedded Tomcat and nothing else: the only auto-configurations
are the ones that apply the `server.*` settings and the time limit of a stop, and the wiki's own listener still starts the engine. Every servlet,
filter and listener is registered in Java code in `com.wikantik.boot` (`wikantik-war`); the filters are one ordered
list. No Spring type is used in the rest of the code: no beans for wiki services, no Spring MVC, no Spring Security,
no actuator. A setting that Boot has a name for is in `application.properties`; the rest is in `WikiContainer`. The
versions of our libraries stay in the root pom. The Spring Boot BOM is **not** imported, only `spring-framework-bom`,
because Boot's version list would move our libraries (in the prototype, Jackson went backwards). This replaces the "no
DI framework" sentence of ADR-0008; the rest of ADR-0008 holds.

Alternatives considered. *Boot inside the existing Tomcat image*, keeping `web.xml`, `server.xml`, Cargo and every
script: the smallest change, but it leaves two container setups to understand across the products, which is what the
migration is meant to end. *Read `web.xml` at startup*, as the throwaway prototype did: nothing to transcribe, but it
keeps a file that looks as if it configures the container and does not. That is how the prototype lost the CSRF filter,
and its integration tests still passed.

Consequences, accepted deliberately. Putting `Wikantik.war` into one's own Tomcat is no longer supported. `web.xml` is
gone, and with it container-managed sign-in, which needed an edited one. Boot ignores `web.xml`, `web-fragment.xml` and
Tomcat's `conf/` folder, so what those supplied is now written out: a committed inventory,
`wikantik-war/src/main/surface/container-surface.json`, lists what the container must register, and
`ContainerSurfaceTest` compares it with the running server. Adding a servlet or filter means editing the code and the
inventory. The image, a workstation and the integration tests start the application the same way
(`bin/wikantik-run.sh`), which puts the settings folder ahead of the WAR on the class path, something `java -jar`
cannot do. URLs, the API, settings files and the database schema did not change.

The later stages, Spring creating the wiki's services, Spring MVC controllers and Spring Security for sign-in, each need
their own design and decision; stage 1 commits to none of them.

Design and measurements: `docs/superpowers/specs/2026-12-23-spring-boot-stage-1-design.md`.
