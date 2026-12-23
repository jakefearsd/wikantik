# The endpoints are Spring MVC controllers behind our own mapping and adapter

Stage 3 of the move to Spring Boot (ADR-0012): the REST, SCIM, feed, attachment, analytics and health endpoints were
75 or so servlets, each registered by name in `WikiServlets`. Spring MVC controllers are what the other Simple Agility
products use, and what Spring Security and Spring's tests expect to find. The condition was that no client can tell:
the same status, headers and body for every method on every URL. Decided 2026-12-23.

Decision. Every endpoint is a `@RestController` that names its URLs in `@RequestMapping` on the class, has one annotated
method per HTTP method, and gets the engine in its constructor. The methods keep the names and parameters of a servlet
(`doGet( HttpServletRequest, HttpServletResponse )`) and write their answer themselves with Gson (`RestJson`).
`com.wikantik.http.mvc` holds what is ours in between, five small classes:

- `ControllerDispatcher`, a `DispatcherServlet`, is registered for exactly the controllers' URL patterns. The container
  matches a request, as before, so precedence, `getServletPath()`, `getPathInfo()`, decoding, trailing slashes and `;`
  parameters are the container's, and the filters see what they always saw. It is never registered for `/`.
- `ControllerMapping` finds the controller by the pattern the container matched, and its method by the HTTP method.
- `ControllerMethods` reads a controller's annotations, and refuses what the container could not match or call.
- `ControllerAdapter` calls the method. There are no argument resolvers, message converters or views, and what a
  controller throws reaches the container unchanged, which makes the error page through `/api-error`.
- `HttpController`, the base class, answers every other method as the container's own `HttpServlet` does (405 with
  `Allow`, 400, 501, `OPTIONS`).

The container sets upload limits, asynchronous support and creation at startup per servlet, not per URL. So there are
four registrations of the same dispatcher: long polls, uploads up to 50 MB, imports up to 200 MB, and all others
(`SpringMvcConfig`). Controllers are lazy beans, listed in `WikiControllers` rather than found by scanning, so a
constructor that does not fit fails the compiler and starting the container alone starts no wiki.

Alternatives considered. *Spring's `RequestMappingHandlerMapping` and `RequestMappingHandlerAdapter`*: the usual way,
but they match on their own parsed path, answer 405, `OPTIONS` and `HEAD` differently, turn exceptions into answers, and
would leave `getPathInfo()` empty or relative to another prefix for 75 classes that read it. Each difference could be
configured or wrapped away; together that was more code than the mapping and adapter. *One dispatcher for `/api/*`,
`/admin/*` and so on*: fewer patterns, but the container would no longer decide that `/api/search/x` is not
`/api/search`, and unknown URLs would answer differently. *Path variables and return values now*: that would rewrite the
endpoints and their 150 test classes in the same step as the framework, with nothing left to compare against.

Consequences. Spring types are used in the modules that hold controllers, which replaces ADR-0012's sentence that they
stay in `com.wikantik.boot`. `ControllerMapping` and `ControllerDispatcher` look controllers up in the application
context; ADR-0013 allowed that to `EngineServiceRegistry` alone, and `DecompositionArchTest` now names these two as well. A URL pattern that the container cannot match (`{id}`, `/a/*/b`), a handler method without
its annotation, and two controllers for one URL are refused when the application starts. `ContainerSurfaceTest` still
compares every endpoint with `container-surface.json`, reading the controllers instead of the servlets, and fails for a
controller nobody registered. `HttpContractTest` and `HttpContractIT` compare the answers with files recorded from the
servlets. Tomcat answers `TRACE` before it calls a servlet and lists the methods it finds in the servlet's class, which
is now the dispatcher's; `TraceRefusalValve` puts the controller's list there. In the log, the container names the
dispatcher (`Controllers`) where it named the servlet, for an exception that leaves a controller; the stack trace names
the class. Spring destroys the controllers before the container stops the engine, and after the connector
has interrupted the requests still running at the end of the graceful stop and waited for them.

Design: `docs/superpowers/specs/2026-12-23-spring-boot-stages-2-4-design.md`, stage 3.
