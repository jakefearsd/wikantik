# Shared Sign-out Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A Keycloak back-channel logout call ends the wiki sessions and remember-me records that came from that Keycloak session.

**Architecture:** `POST /sso/backchannel` checks the signed logout token (Nimbus) and hands issuer, `sid` and `sub` to an in-memory index of live HTTP sessions and to `login_token`, which gains those three columns. Every SSO login and every restore from a remember-me record binds the HTTP session to its provider session.

**Tech Stack:** Java 25, Jakarta Servlet 6, pac4j 6.7.1, Nimbus oauth2-oidc-sdk 11.39, PostgreSQL, JUnit 5, Mockito, Keycloak 26.8.3 (IT).

**Spec:** `docs/superpowers/specs/2026-12-23-shared-sign-out-design.md`

## Global Constraints

- Endpoint `POST /sso/backchannel`, form field `logout_token`, body 16 KB at most, every answer `Cache-Control: no-store`.
- Answers: 200 valid (matched or not); 400 anything else, no reason in the body; 404 no OIDC client; 405 other methods; 500 records could not be deleted (live sessions are ended all the same).
- `iat` at most 5 minutes old. Accepted sign-outs are remembered for 1 minute, the newest 1000.
- Tokens are never logged. Junk is logged at DEBUG; a rightly signed token with wrong claims, and unfetchable keys, at WARN.
- No new `wikantik.*` setting. Database access only through `com.wikantik.jdbc`. No empty catch blocks.
- The working tree holds the owner's uncommitted work: no stash, checkout or restore. **No commits** until the owner says so; each task ends with its tests green instead.

## Review Focus

1. The database is down when the call arrives: live sessions must still end, and the answer is 500. (Task 3)
2. A reader signs in again seconds after signing out: the new sign-in must not be refused by the memory of the old sign-out, also when that named only a `sub`. (Task 3)
3. A sign-out lands between binding the session and writing its remember-me record: no record may be left. (Task 4)
4. A reader signs in with a password in a browser that had an SSO session: the provider can no longer end it. (Task 4)
5. A session ends in another thread while a request uses it, or was invalidated already: no error, the other sessions still end. (Task 3)

---

### Task 1: Remember-me records know their provider session

**Files:**
- Create: `bin/db/migrations/V106__login_token_sso_session.sql`, `wikantik-main/src/main/java/com/wikantik/auth/login/ProviderSession.java`
- Modify: `wikantik-main/src/main/java/com/wikantik/auth/login/LoginTokenStore.java`
- Test: `wikantik-main/src/test/java/com/wikantik/auth/login/LoginTokenStoreTest.java`

**Interfaces — Produces:**
- `record ProviderSession( String issuer, String sid, String subject, Instant issuedAt )`; `issuer` and `subject` required, `sid` null when the provider names none.
- `LoginTokenStore.issue( String token, String loginName, ProviderSession from, Instant expires )`: origin `sso`.
- `Optional< ProviderSession > LoginTokenStore.providerSessionOf( String token )`: `issuedAt` is the record's `created`; empty for records without an issuer.
- `int LoginTokenStore.deleteFor( ProviderSession ended )`: by issuer and `sid`, or by issuer and `subject` when `sid` is null.

- [x] Write failing tests: the record round-trips; deletion by `sid` leaves the same subject's other `sid`; deletion by `subject` takes both; another issuer with the same `sid` stays; password and pre-V106 records (null columns) stay in every case and answer empty.
- [x] Run `mvn -o -q -pl wikantik-main test -Dtest=LoginTokenStoreTest`; expect compilation failure.
- [x] Migration: `ADD COLUMN IF NOT EXISTS sso_issuer / sso_session / sso_subject TEXT`, and partial indexes on `sso_session` and `sso_subject` where not null. Existing grants suffice. Implement the store.
- [x] Rerun; expect PASS.

### Task 2: Checking a logout token

**Files:**
- Create: `wikantik-main/src/main/java/com/wikantik/auth/sso/LogoutTokens.java`
- Modify: `wikantik-main/src/main/java/com/wikantik/auth/sso/SSOConfig.java`
- Test: `wikantik-main/src/test/java/com/wikantik/auth/sso/LogoutTokensTest.java`

**Interfaces — Produces:**
- `LogoutTokens( Issuer issuer, ClientID client, JWKSource< SecurityContext > keys, Clock clock )`
- `Optional< ProviderSession > LogoutTokens.check( String token )`: empty when refused (logged as the constraints say); `issuedAt` is the token's `iat`; `subject` may be null here when only a `sid` came.
- `Optional< LogoutTokens > SSOConfig.logoutTokens()`: empty without an OIDC client or while the provider does not answer; built once from the discovered metadata, with the default rate limit and cache of `JWKSourceBuilder`. `boolean SSOConfig.hasOidcClient()`.

- [x] Write failing tests with RSA keys made in the test. Accepted: `sid` and `sub`; `sid` only; `sub` only; `typ` absent, `JWT`, `logout+jwt`. Refused: another key; `alg` none; HS256 keyed with the public key; wrong `iss`; wrong `aud`; expired `exp`; `iat` 6 minutes old; `iat` missing; no logout event; a `nonce`; neither `sub` nor `sid`; an ordinary ID token; junk, empty and null.
- [x] Run `-Dtest=LogoutTokensTest`; expect compilation failure. Implement with `LogoutTokenValidator` and a `JWSVerificationKeySelector` limited to the RS, PS and ES families. Rerun; expect PASS.

### Task 3: Finding and ending the sessions

**Files:**
- Create: `wikantik-main/src/main/java/com/wikantik/auth/sso/SsoSessions.java`
- Modify: `SSOConfig.java` (owns one: `SsoSessions sessions()`)
- Test: `wikantik-main/src/test/java/com/wikantik/auth/sso/SsoSessionsTest.java`

**Interfaces — Produces:**
- `boolean bind( HttpSession session, ProviderSession from )`: false when it has been ended already.
- `boolean hasEnded( ProviderSession from )`
- `int end( ProviderSession ended, LoginTokenStore records ) throws SQLException`: `records` may be null.
- `static void forget( HttpServletRequest request )`, `static Optional< ProviderSession > of( HttpServletRequest request )`

The binding is a session attribute that is an `HttpSessionBindingListener`: bound adds it to the index, unbound removes it, so expiry, invalidation, a changed session ID and pac4j's copy into a renewed session need no other code. It is not serializable, so Tomcat drops it when it stores sessions, and the next login binds again.

`end` works in this order, which the races depend on: remember the sign-out, delete the records, end the sessions; a database failure is thrown only after the sessions have ended. `bind` adds to the index first and asks `hasEnded` second. A remembered sign-out without a `sid` matches only sign-ins whose `issuedAt` is not after its own.

- [x] Write failing tests: ends by `sid` only that session; by `subject` all of them; another issuer stays; an unbound or expired session is gone from the index; the attribute moved to a new session is found there; `bind` after `end` answers false, and true again after 61 seconds; a later sign-in after a `sub`-only sign-out binds; the 1001st sign-out pushes the first out; `invalidate()` throwing `IllegalStateException` on one session still ends the next; a store that throws `SQLException` still ends the sessions, then throws.
- [x] Run `-Dtest=SsoSessionsTest`; expect compilation failure. Implement. Rerun; expect PASS.

### Task 4: Every login binds

**Files:**
- Modify: `DefaultAuthenticationManager.java` (`attemptContainerOrSsoLogin`), `CookieAuthenticationLoginModule.java`, `SSOCallbackServlet.java`, `SsoRefusal.java`, `wikantik-rest/.../AuthResource.java` (`handleLogin`)
- Test: `SSOCallbackServletTest.java`, `CookieAuthenticationLoginModuleCITest.java`, `AuthResourceTest.java`

**Interfaces — Produces:**
- `SsoRefusal.ENDED( "sso_callback_failed" )`
- `Optional< String > CookieAuthenticationLoginModule.issueForSso( Engine, HttpServletResponse, String username, boolean secure, Duration life, ProviderSession from )`; SAML sign-ins keep the existing `issue`.
- `static Optional< ProviderSession > CookieAuthenticationLoginModule.providerSessionOf( Engine, HttpServletRequest )`

- [x] Write failing tests: an OIDC callback binds the session and stores `iss`, `sid` and `sub` with the record; a sign-in already ended goes to `/login?error=sso_callback_failed`, signed out, with no record; a sign-out landing while the record is written leaves no record; a restored session is bound from its record; a restore whose provider session has just ended signs nobody in; a password login unbinds; SAML binds nothing and works as before.
- [x] Run the three test classes; expect the new tests to fail. Implement: after `SSOLoginModule` succeeds bind from the ID token in the stored profile; after `CookieAuthenticationLoginModule` succeeds bind from the record; after writing the record ask `hasEnded` again, and if so delete the record and refuse. Rerun; expect PASS.

### Task 5: The endpoint

**Files:**
- Create: `wikantik-main/src/main/java/com/wikantik/auth/sso/SsoBackChannelLogoutServlet.java`
- Modify: `wikantik-war/src/main/webapp/WEB-INF/web.xml`, `wikantik-http/.../CsrfProtectionFilter.java`
- Test: `SsoBackChannelLogoutServletTest.java`, `CsrfProtectionFilterTest.java`

- [x] Write failing tests: each row of the answer table; `no-store` on all; a body over 16 KB is 400 without being parsed; the body is read from the stream, never through `getParameter`; the CSRF exemption holds for `/sso/backchannel` and not for `/sso/backchannel/x`.
- [x] Run both; expect failure. Implement and map the servlet. Rerun; expect PASS.

### Task 6: Against a real Keycloak

**Files:**
- Modify: `wikantik-it-tests/wikantik-it-test-sso/pom.xml` (`extraHosts` `host.docker.internal:host-gateway` on Keycloak), `accounts-realm.json` (`backchannel.logout.url`, `backchannel.logout.session.required`), `BrokeredSignInIT.java`

- [x] Add `signingOutElsewhereEndsThisBrowserOnly`: one person in two browsers; end the first one's Keycloak session through the admin API; within 10 seconds the first is signed out, still so on a second request with its remember-me cookie, and has no `login_token` row; the second is still signed in.
- [x] Add `aRestoredSessionIsEndedToo`: drop the browser's `JSESSIONID`, let the remember-me cookie restore it, end the Keycloak session; it is signed out.
- [x] Add `aForgedLogoutTokenEndsNobody`: 400, and the reader is still signed in.
- [x] Run `bin/run-tests.sh --module sso`; expect PASS. To see the first test detect the defect, run it once with the realm's `backchannel.logout.url` removed; expect FAIL.

### Task 7: Documentation, review and gate

- [x] `docs/admin/SingleSignOn.md` ("Signing out"): the endpoint, the two client settings, the edge rule, the limit of a missed call. `docs/developer/ProjectReference.md` if it lists `/sso` endpoints. `CHANGELOG.md` under Unreleased.
- [x] One fresh review of the whole diff against spec and plan; fix what holds up.
- [x] `bin/run-tests.sh --parallel 3` through `bin/agent-build.sh`; expect SUCCESS.
- [x] Wiki: a new decision log entry (address, client settings, edge), status on `AccountsRealmSignInPlan`, and the request to the back-office suite on SA-INIT-11.
