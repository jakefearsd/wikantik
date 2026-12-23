# Spring Security signs readers in and orders the checks; the wiki keeps the rules

Stage 4 of the move to one Java stack ([ADR-0012](0012-spring-boot-runtime.md)). Pressroom signs its users in with Spring
Security. Wikantik did it with pac4j, and its access checks were sixteen servlet filters whose order was a list of calls. Two
libraries for the same standards mean two sets of security notices to follow and two ways to read a sign-in log. Decided
2026-12-23.

Decision, single sign-on. OpenID Connect uses `spring-security-oauth2-client` and `-oauth2-jose`, SAML
`spring-security-saml2-service-provider`; pac4j is gone. The wiki uses their parts (registration, token exchange, decoders,
response checks) behind its own `SsoClient`, not their servlet filters, because the filters bring their own addresses,
start-up discovery and session handling. What a provider said reaches the wiki as one small type of its own, `SsoAssertion`.
Accounts, sessions, sign-out and refusals never see a library's type. That makes this the first Spring code outside
`com.wikantik.boot`: Spring types stay inside `com.wikantik.auth.sso`, in the classes named `Oidc*` and `Saml*`.

Decision, the checks. `com.wikantik.boot.SecurityConfig` builds `FilterChainProxy` chains, one per path prefix, from the
wiki's existing filters. They stand at three places of the container's chain: who may come in, response headers, CSRF. One
place would have been simpler and would have changed answers: today a refused sign-in carries no security headers, and a page of
the frontend is served before a CSRF token is asked for. `HttpSecurity` is not used, since each of its defaults changes an
answer. Requests are matched with the container's own rule for url-patterns (`ContainerPatterns`), and the firewall lets
everything pass that Tomcat lets pass. `WikiAuthenticationFilter` offers Spring an `Authentication`, read from the wiki session
when somebody asks. The wiki session remains the only record of who is signed in, and `AuthorizationManager` still decides about
pages.

Alternatives considered. *Spring's sign-in filters with `HttpSecurity`*, as in Pressroom: less code of our own, but the
addresses registered at the identity providers, the sign-in's session handling and a wiki that starts while its provider is
down would all have changed. *Keep pac4j and only wrap the filters*: leaves the second library, which was the reason to act.
*Rewrite the filters as Spring authentication providers*: the rules would have moved with their tests, for no gain a reader
or an administrator could notice.

Consequences, accepted deliberately. The registered redirect addresses, request parameters, metadata and end-session addresses
are pinned by tests that were first passed by the pac4j code (`SsoRegisteredAddressTest`, `OidcSignInConversationTest`,
`SamlSignInConversationTest`); one visible remnant is the provider name `pac4j-saml` in SAML requests.
`FilterChainRecordTest` compares some three thousand answers with a record made before the change. A few checks of SAML
responses and ID tokens became stricter where Spring insists. The inventory `container-surface.json` lists the filters inside the
chains like the others and names their `chain`; `ContainerSurfaceTest` also fails when a filter is missing from a narrower
chain whose paths it covers. A SAML installation adds `spring-security-saml2-service-provider` to the application, where it
added `pac4j-saml` before.
