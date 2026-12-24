# Shared sign-out: the wiki accepts Keycloak's back-channel logout

**Status:** approved by Jake, 2026-12-23. Phase 2 of `AccountsRealmSignInPlan` on the wiki, for the wiki only. Binding
decision: SA-69 ("signing out of one product signs out of all").

## Intent

A reader who signs out of the blog is signed out of the wiki too, in that browser, and no remember-me cookie signs them
back in. The other direction exists already: signing out of the wiki ends the Keycloak session (`SsoSignOut`), and
Keycloak tells the other products.

## Goals

- A valid logout token ends every wiki session that came from that Keycloak session, restored ones included.
- It deletes the remember-me records that came from it.
- A forged, expired or wrongly addressed token ends nobody's session.
- The same person's session in another browser stays, as do password sign-ins.

## Non-goals

- Switching the wiki to Keycloak, the "Connect" flow, sign-in on arrival (`prompt=none`), and SAML single logout.
- Changing the realm: the back-office suite's own work, see Handover.
- Repeating a missed call. Keycloak calls once. If the wiki is down then, the remember-me record works until it expires
  (`wikantik.cookieAuthentication.ssoExpiryHours`, 12 hours).

## Approaches

1. **Our own endpoint, with the Keycloak session stored beside each remember-me record. Picked.** It works across a
   restart and a blue/green switch, and costs nothing on an ordinary request.
2. pac4j's own logout handling on `/sso/callback`. It knows its session store only: not the remember-me records, nor a
   session restored from one.
3. Checking on every request whether the Keycloak session has ended. Right with any number of active instances, but a
   database query for each request, for something rare. The proxy sends all traffic to one active slot, so it isn't needed.

## Design

**Endpoint.** `POST /sso/backchannel`, form field `logout_token`.

| Answer | When |
|---|---|
| 200 | The token is valid, whether or not a session matched |
| 400 | Anything else, with no reason in the body. The log has it |
| 404 | Single sign-on is off, or has no OpenID Connect client |
| 405 | Any other method |
| 500 | The token is valid but the remember-me records could not be deleted. Live sessions are ended all the same |

All answers are `Cache-Control: no-store`. The exact path is exempt from the CSRF check: the signed token is the whole
credential. Nothing on the way may call `getParameter` before the size check, 16 KB at most.

**Token check.** Nimbus `LogoutTokenValidator` against the discovered provider's keys: signature with a public-key
algorithm, `iss`, `aud`, the logout event, `sub` or `sid` present, no `nonce`. Added here: `iat` at most 5 minutes old. A replayed
token can only end the same sessions again, or, when it names no session, those the person has started in the few minutes
since; so none is remembered. Junk that anybody can post is logged at DEBUG; a
rightly signed token with wrong claims, and keys that cannot be fetched, at WARN. Tokens are never logged. A stranger
must not be able to make the wiki fetch the provider's keys at will.

**What a session knows.** At an OpenID Connect sign-in the ID token's `iss`, `sid` and `sub` are kept with the HTTP
session, and written to the remember-me record. A session restored from that record gets them from it.

**Migration V106** adds `sso_issuer`, `sso_session` and `sso_subject` to `login_token`, all nullable, with an index for
the lookups. Records from before have none: they are not matched, and expire within 12 hours.

**What ends.** A token with a `sid` ends the sessions and records with that issuer and `sid`. A token with only a `sub`
ends all with that issuer and `sub`. The HTTP session itself is invalidated, not just the wiki session: the provider's
profile is kept in it and would sign the person in again. Invalidating it also ends live co-editing, as an expired
session does.

**A session that is no longer the provider's.** A password sign-in in the same HTTP session drops the three values, so
the provider cannot end it.

**Timing.** A sign-out can arrive while its sign-in is still completing. Each accepted one is remembered in memory for a minute
(the newest 1000). A sign-in it names is refused: the session ends, no remember-me record stays, and the reader is on the
login page.

**No new setting.** The endpoint exists when OpenID Connect sign-in is on. With Google directly it refuses everything,
since Google sends no such tokens.

## Tests

- Unit: each refusal of a token; matching by `sid`, and by `sub`; another browser and a password session left alone; a
  restored session ended; the overtaken sign-in; the size limit; the CSRF exemption for the exact path only.
- Database (`PostgresTestDb`): the new columns, deletion by `sid` and by `sub`, old records untouched.
- Integration (`wikantik-it-test-sso`, real Keycloak): two browsers signed in; ending one Keycloak session signs out
  that browser, after a reload and with its remember-me cookie, and not the other.

## Addition, 2026-12-24: the ID token is kept with the record

The rehearsal of the Keycloak switch showed that a session restored from its remember-me record signs out badly: it has no
ID token, so Keycloak asks "Do you want to log out?", and a reader who leaves that page is signed in again by the next
click. That is no rare case: a session ends after 60 idle minutes.

`login_token.sso_id_token` (V107, nullable) keeps the token, and a restored session gets it back. In the session rather
than looked up at the sign-out, because a session in use can outlive the 12-hour cookie. Keycloak accepts an expired token
as the hint. For a provider without a sign-out address (Google) nothing is kept. Not chosen: a silent `prompt=none` round trip before the sign-out, which adds redirects and fails when the
provider is slow; and encrypting the token, since what it says about the person is in `users` anyway, and all it can do is
name the session to end.

## Handover

- **Back-office suite:** on the client `wikantik` in `accounts`, `backchannel.logout.url` =
  `https://wiki.wikantik.com/sso/backchannel` and `backchannel.logout.session.required` = `true`, in
  `bin/keycloak-products.py`.
- **Home-network ingress:** the path must not be blocked or challenged at the edge.
- Both go into a new decision log entry, since they bind other repositories.

## Left to the builder

Class names, the shape of the in-memory index, the index definition in V106, and the log wording.
