# The engine's services are Spring beans

Stage 2 of the move to Spring Boot (stage 1: [ADR-0012](0012-spring-boot-runtime.md)). The later stages need wiki
services in controllers and filters through the constructor. Until now `WikiEngine` kept them in a map by type, in
`EngineServiceRegistry`, and seven more in fields of its own. Decided 2026-12-23.

Decision. `EngineServiceRegistry` has no map any more. Each service is a bean in a Spring
`DefaultListableBeanFactory`, named after the type it is registered under:

- **Which factory.** The application's own when the engine runs inside the Spring application, found through the servlet
  context. Otherwise (tests, command-line tools) a private one per engine, so engines in one JVM stay apart.
- **Managers.** `ManagerBeans` describes the class-mapped managers in creation order. `ComponentInstaller` has Spring
  create one, initializes it, and goes on to the next, on the start-up thread. `ini/classmappings.xml` and the
  `PROP_*_IMPL` settings still choose the class.
- **Everything else** a wiring helper builds is registered with `engine.setManager( Type.class, impl )`, as before. The
  former fields (audit, query log, briefing log, content opportunities, agent reports, dense index, bundle section
  sources) and the `WikiSubsystems` bundle are beans too; their accessors on `WikiEngine` are unchanged.
- **The datasource boot stays a list of guarded steps.** An optional subsystem that fails must not stop the wiki, which a
  Spring context cannot express.
- **`getManager` never creates.** It answers `null` for a service that does not exist yet. Creating on demand would
  change the order and could end in a cycle.

The singleton Spring holds is not the service but a small holder, a `FactoryBean` that hands out the current one.
Spring can replace a singleton only by destroying it together with every bean that was given it, and leaves a moment
without any. With a holder, `setManager` changes one field: no destroy method runs, controllers stay, and another
thread sees the old service or the new one. It also gives each bean exactly the type it is registered under, so
injecting `PageManager` is as unambiguous as `getManager( PageManager.class )`. When one object is registered under an
interface and again under its class, the interface is the primary bean.

Spring destroys no service. `EngineServiceLifecycle` keeps closing them in its own order. The application context
forgets its beans before the container stops the engine, so the registry takes the holders over at that moment.

Alternatives considered. *`@Configuration` with `@Bean` methods*: the engine starts while Spring starts its web server,
after configuration classes have been read; the settings that choose the classes are the engine's; and every one of
about 1,800 engines a test run builds would pay for reading the class. *Plain singletons*: see the holder above.
*A bean factory class of our own*: replacing would be possible there, but every application context, also in tests,
would have to be built with it. *A HotSwappableTargetSource proxy*: `instanceof` checks on implementations would fail.

Consequences. A bean created after the engine started can take `Engine`, `PageManager` or `WikiSubsystems` in its
constructor. It keeps what it was given when a service is replaced later; ask the engine where that matters.
`WikiSubsystems` exists only when the database subsystems started, so take an `ObjectProvider` where the wiki must run
without. A lookup costs about 6 ns instead of 1.5 ns, and an engine start about 1 ms more. Spring's `BeanFactory` and
`ApplicationContext` are allowed in `EngineServiceRegistry` only: `getBean` would be a second service locator
(`BeanFactoryArchTest`, R-6, which also names the few classes of the start-up and of Spring MVC that need them). `WikiEngine` may hold no service in a field, whatever its name (R-5). The rest of
[ADR-0008](0008-late-bound-service-registration.md) holds: where to register a service, and when a snapshot is rebuilt.

Design: `docs/superpowers/specs/2026-12-23-spring-boot-stages-2-4-design.md`.
