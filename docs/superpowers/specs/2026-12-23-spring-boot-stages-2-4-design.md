# Spring Boot stages 2 to 4: wiring, MVC, Security

Status: approved by the owner on 2026-12-23 ("take the rest of the migration to complete parity", autonomously, no functional change, no loss of tests). Stage 1 is live in 2.10.0. Overview: wiki page `SpringBootMigrationDesign`.

## Goal

Wikantik uses the same framework for the same job as Pressroom: Spring holds the services, Spring MVC answers the REST API, Spring Security carries sign-in and request protection. A reader, an editor, an operator, an API client and an identity provider notice nothing.

## Rules for all three stages

1. **No functional change.** URLs, methods, status codes, headers, bodies byte for byte, cookies, settings keys and defaults, log event names, metric names, redirect addresses registered at identity providers, start and stop order. A difference found by a test is a defect in the new code, never a reason to edit the test's expectation.
2. **No test is deleted, disabled or weakened.** A test may be adapted only where it names a class or constructor that changed; its assertions stay. A test of a class that disappears moves to the class that took over the behaviour, assertion by assertion. Test count and line coverage per module end at or above 2.9.26. Coverage floors, PMD ledger, ArchUnit rules and every other gate stay; a rule that names a replaced class is rewritten to guard the same thing on the new one.
3. **Test first** for every behaviour the new framework could change silently (see each stage). Such a test must pass on the old code before the new code exists.
4. No Spring Boot BOM import, no Boot starters that switch on defaults we do not control: only named auto-configurations or explicit `@Bean`s. Versions in the root pom, equal to those Boot 4.2.1 names.
5. Jackson does not replace Gson for the wiki's own answers. Pretty printing, field order, `null` handling and UTC dates are part of the API.
6. Never swallow an exception.

## Stage 2: Spring wiring

Today `WikiEngine` keeps its services in `EngineServiceRegistry`, a map by type, created in a fixed order by `ComponentInstaller` and by the wiring helpers.

- The map goes away. Services are beans in a Spring `DefaultListableBeanFactory`: the application's own when the engine starts inside the Boot application, a private one when a test or a command-line tool starts an engine alone.
- The 27 class-mapped managers become bean definitions in a configuration class. The class mapping (`ClassUtil`, `classmappings.xml`, `PROP_*_IMPL`) still decides the implementation. They are created in today's order, one after another, on the start-up thread.
- **A lookup never creates a service.** `getManager( X )` answers `null` for a service not created yet, as now. Creating on demand would change the order and could deadlock on a cycle.
- What the wiring helpers build is registered as beans too, including the services that are loose `WikiEngine` fields today. The ordered datasource boot stays a sequence of guarded steps: an optional subsystem that fails must not stop the wiki, which a plain Spring context cannot express.
- `setManager` stays for tests and late binding; replacing a service must not call destroy methods on the old one.
- The engine itself is the bean `wikiEngine`. Controllers and filters receive it by injection. Shutdown order stays that of `EngineServiceLifecycle`; Spring must not destroy services a second time.
- DecompositionArchTest's rules keep their intent (who may look services up, no fields on `WikiEngine`).

## Stage 3: REST on Spring MVC

- `RestServletBase` stops being a servlet. The resources become `@RestController`s with one method per HTTP verb and the URL pattern declared on the class, taking the engine through the constructor. Bodies, status and headers are still written with `RestJson`, so existing tests keep calling the same methods and prove the behaviour.
- The attachment, feed, sitemap, recent-articles, health, metrics, drain, analytics proxy and SCIM servlets follow the same way. The MCP and tool servers stay servlets of the MCP SDK, registered by their initializers. `/api-error` stays reachable as the error page.
- One `DispatcherServlet` configuration, registered for exactly the prefixes the servlets have today, never for `/`: Tomcat's default servlet keeps the static files. Upload limits stay per URL (50 MB attachments and ingest, 200 MB Obsidian import) through separate registrations over the same application context. Uploads are parsed by the container when a controller asks for them.
- What must stay the same and is easy to lose, each with a test first: the 405 answer with its `Allow` header and CORS headers; `OPTIONS` = 200 without a body; `HEAD`; `TRACE`; unknown paths below a prefix; path information after the prefix (decoding, trailing slash, `;` parameters, spaces, umlauts); an exception that leaves a controller; an exception after the answer began; asynchronous long polls and their timeouts; per-URL multipart limits; charset of answers without a body; controllers created at start-up or first use; shutdown callbacks.
- `ContainerSurfaceTest`'s inventory keeps one entry per resource with its patterns, so a lost URL still fails the build. API reference drift checks read the new registrations.

## Stage 4: Spring Security

- `springSecurityFilterChain` takes the place of the wiki's own order of security filters: Basic, attachment keys, remember-me, forced password change, admin check, SCIM and CSRF, and the response headers. The wiki's filter classes that hold the rules stay and are placed in the chain; Spring Security's own defaults (headers, CSRF token, request cache, anonymous user, logout URL, form login, session creation) are off unless they reproduce today's behaviour exactly.
- `HttpFirewall`: Tomcat already refuses what it refuses. Spring's strict firewall would refuse more, so a pass-through firewall is used and tested with the malformed URLs of `surface-compare.py`.
- Every signed-in request also carries a Spring `Authentication` made from the wiki session (name, roles and groups), so later code can use it. Page permissions stay with the wiki's `AuthorizationManager`.
- Single sign-on moves from pac4j to `spring-security-oauth2-client` (OIDC) and `spring-security-saml2-service-provider` (SAML). All `wikantik.sso.*` settings keep their names, defaults and meaning. The callback address sent to the provider is character for character the same, because it is registered there. Kept: PKCE S256, `state`, `nonce`, identity-provider hint, account link claim, issuer and subject binding, refusal reasons, return path, one session id change per sign-in, remember-me for 12 hours, sign-out at the provider, back-channel sign-out, discovery only when first needed (a provider that is down never stops the wiki from starting), same log events.
- pac4j leaves the dependencies.

## Proof

Per stage: the unit, integration and Docker suites of `bin/run-tests.sh --all`; the request comparison against the image of the stage before, extended to every method on every URL; coverage per module against 2.9.26. After stage 4 also: blue/green from 2.10.0 and back, and the load comparison (no more than 5 % slower).

Commits stay local, one per stage at least. Release and deployment of stages 2 to 4 are the owner's decision.
