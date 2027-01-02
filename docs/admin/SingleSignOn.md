# Single Sign-On (SSO) Configuration

Wikantik supports Single Sign-On via [Spring Security](https://docs.spring.io/spring-security/reference/) as an
OpenID Connect (OIDC) and/or SAML 2.0 service provider. This is the
**authoritative operator reference** for configuring SSO. The implementation
lives in `wikantik-main/src/main/java/com/wikantik/auth/sso/` (`SSOConfig`,
`OidcSsoClient`, `SamlSsoClient`, `SSOLoginModule`, `SSOCallbackServlet`, `SSORedirectServlet`,
`SSOAutoProvisionService`, `SsoAccounts`, `SsoSignOut`). The historical design notes in
[OAuthImplementation.md](../archive/OAuthImplementation.md) and [FullOAuth.md](../archive/FullOAuth.md)
are superseded and kept only for context.

**`SSORedirectServlet` (`/sso/login`)** is the entry point of the SSO flow. It
locates the appropriate client (selected by an optional `client_name`
query parameter; falls back to the first configured client), requests a
redirection action from it, and sends the browser to the Identity Provider. If
SSO is disabled or unconfigured it responds 404; configuration errors respond
500; no matching client redirects to `/login?error=no_sso_client`; any other
failure redirects to `/login?error=sso_redirect_failed`. For OIDC it first checks
that the provider answers (the result is reused for a minute, an outage for 15
seconds) and otherwise redirects to `/login?error=sso_unavailable`; reading and
password sign-in do not depend on the provider. **`SSOCallbackServlet`
(`/sso/callback`)** receives the IdP response; a failure there redirects to
`/login?error=sso_callback_failed`, and a sign-in the wiki itself declines to one of
the codes under [Refused sign-ins](#refused-sign-ins).

SSO coexists with traditional username/password login — it is purely additive.
When enabled, the SPA login page shows a provider button alongside the local
login form.

> **Related — IdP provisioning:** SSO is the *login* path: it authenticates
> users and auto-provisions local profiles on first login. If your IdP also
> manages group membership or needs to create/deactivate accounts out-of-band,
> see [ScimProvisioning.md](ScimProvisioning.md) — the SCIM 2.0 server at
> `/scim/v2/*` covers the IdP *provisioning* path and complements SSO.

## Quick start (Google OIDC)

In `wikantik-custom.properties`:

```properties
wikantik.baseURL = https://wiki.example.com/
wikantik.sso.enabled = true
wikantik.sso.type = oidc
wikantik.sso.oidc.discoveryUri = https://accounts.google.com/.well-known/openid-configuration
wikantik.sso.oidc.clientId = <client-id>.apps.googleusercontent.com
wikantik.sso.oidc.clientSecret = <client-secret>
wikantik.sso.oidc.scope = openid profile email
# Google sends no preferred_username, so key the login name on email.
wikantik.sso.claimMapping.loginName = email
```

Register the **redirect URI** `wikantik.baseURL + /sso/callback`
(e.g. `https://wiki.example.com/sso/callback`) with the provider. It must
exactly match — for a single configured client Wikantik deliberately uses a
clean, parameter-free callback URL (no `?client_name=` suffix), because strict
IdPs such as Google reject any query string on the `redirect_uri`.

> **`wikantik.baseURL` must be set to the public HTTPS origin.** The callback
> URL is derived from it. If it is unset, callbacks fall back to a relative URL
> and OIDC `redirect_uri` validation will fail.

## Keycloak in front of Google

With several sites sharing one sign-in, the wiki signs readers in through a broker
(Keycloak) that passes them on to Google:

```properties
wikantik.sso.oidc.discoveryUri = https://auth.example.com/realms/accounts/.well-known/openid-configuration
wikantik.sso.oidc.clientId = wikantik
wikantik.sso.oidc.clientSecret = <client-secret>
# The alias of the Google provider in the realm: readers never see a Keycloak page.
wikantik.sso.oidc.idpHint = google
# The claim in which the realm passes on Google's own id for the person.
wikantik.sso.accountLinkClaim = google_sub
wikantik.sso.claimMapping.loginName = email
```

In the realm:

- The client is confidential, code flow only, PKCE `S256` (the wiki always sends it).
  Redirect URI: `wikantik.baseURL + /sso/callback`. Post-logout redirect URI:
  `wikantik.baseURL + /`, for example `https://wiki.example.com/`.
- For a sign-out at another site to reach the wiki, set the client's **Backchannel logout
  URL** to `wikantik.baseURL + /sso/backchannel` and switch **Backchannel logout session
  required** on (attributes `backchannel.logout.url` and
  `backchannel.logout.session.required = true`). See [Signing out](#signing-out).
- Set the client's **Home URL** to `wikantik.baseURL + /`. The realm's error pages, for example
  for an email address that already belongs to someone, then have a link back to the wiki.
- Give the realm a browser flow without Keycloak's own login form: `Cookie` and `Identity
  Provider Redirector` (default provider `google`), both `Alternative`. Otherwise a reader who
  cancels at Google is left on a password form that no reader can use.
- Set `prompt` to `select_account` on the Google provider, so that a sign-in after a sign-out asks
  which account to use.
- An importer on the Google provider copies `sub` to the user attribute `google_sub`
  at every sign-in, and a mapper puts it in the ID token.
- **Only administrators may edit `google_sub`.** Whoever can set it can sign in to
  another reader's account.
- Do not let the realm link a new Google account to an existing person by email address
  (the default first-login flow offers this). Give the provider a first-login flow with one
  step, `Create User If Unique`, set to `Required`: a person whose address is taken is then
  refused. An address can get a new owner. The wiki
  drops a remembered identity when `google_sub` changes, but the realm should not mix
  the two people in the first place.

Keycloak gives every person a `sub` of its own, so without `accountLinkClaim` every
reader who signed in with Google before the move would be refused. With it they keep
their account, also when their email address has changed since. Before switching, check
that no two accounts have the same `sso.subject`.

**Going back** means restoring the Google settings, clearing `idpHint` and setting
`accountLinkClaim = sub`. Accounts keep Google's id in `sso.subject`, those made through
Keycloak included, and with `sub` as the link claim they are found under any email
address. With it blank, only an account whose login name still equals the address is.

## Staff through a provider of their own

Staff can sign in through a second OpenID Connect provider, for example another realm of the same Keycloak, while readers
go on through the first. Off by default.

```properties
wikantik.sso.staff.enabled = true
wikantik.sso.staff.discoveryUri = https://auth.example.com/realms/internal/.well-known/openid-configuration
wikantik.sso.staff.clientId = wikantik
wikantik.sso.staff.clientSecret = <the secret of that client>
```

Before the switch goes on, check that an administrator can also sign in with a password: that is the way in when the staff
provider is down.

- Staff start at **Staff sign-in** on the login page (`/sso/staff/login`). An administrator who is signed in as a reader finds
  **Sign in as staff** in the sidebar and on every page of the administration, and comes back to the same page. On the way
  to the administration the provider is asked with `max_age`, so a sign-in there that is too old is made again. The return address to register is `wikantik.baseURL + /sso/staff/callback`. An answer of
  one provider is refused at the other's address.
- The staff provider must be another one than the readers'. The wiki refuses to use one realm for both, and a provider
  whose metadata names another issuer than its discovery address says.
- With the switch on and a setting missing, nobody can sign in as staff and the log says why. Readers are not affected.
- The claim mappings, `identityClaim` and `autoProvision` apply to both.

### Signing in and out of both

- A staff sign-in over the same person's reader session adds to it. Its remember-me cookie stays and brings back a reader.
  Over another person's session, or without one, the staff sign-in stands alone and older cookies are removed. It ends after
  an idle hour like every browser session without such a cookie.
- **Sign out** ends the staff provider's session, comes back to `wikantik.baseURL + /sso/staff/signed-out`, goes on to end the
  readers' one and ends on the front page. Register that address as the staff client's post-logout redirect URI.
- Both providers call the same `/sso/backchannel` when a session ends there; the wiki checks each call with the keys of the
  provider it names. The end of a reader's session ends the browser session. The end of a staff session ends a browser
  session that began there; one with a reader's session beneath it goes on without administrator rights.
- Set **Backchannel logout session required** on the staff client too. In a blue/green pair, add the address only when both
  slots run a release that knows the staff provider: an older one refuses its calls.

- The realm's own idle limit matters. The wiki forgets the staff ID token with the browser session (a restart, an idle hour),
  and **Sign out** then ends only the readers' session. Whoever uses that browser next can sign in as staff without a question
  until the staff realm's session is over, so keep its idle time short.

### Passwords and mail

A password still gives an administrator all their rights. Therefore, while the staff provider is on, "Forgot password" sends
an administrator no password, only the address where staff sign in; another administrator can set one in the administration.
In a reader's session an administrator can change neither their email address nor delete their account. Whoever holds one
area of the administration (a grant of type `admin`) counts as an administrator here.

### Which account

A person has one account for both ways in. `wikantik.sso.staff.accountLinkClaim` (default `google_sub`) names the claim in
which the staff provider passes on the id the account was made with; the wiki looks for the account with that
`sso.subject`. The name and the email address are never used: if they belong to an account that is not linked to the
person, the sign-in is refused. Without the claim a person gets a new account, tied to the staff provider alone.

**Only administrators of the staff provider may edit that claim.** Whoever can set it can sign in to another account.

### Who may administer

With the switch on, administrator rights come with the way a person signed in, not only with their account:

| Signed in | Administrator rights |
|-----------|----------------------|
| Through the staff provider | For `administrationHours` (10) from the moment the provider asked who they are (`auth_time` in the ID token). |
| Through the readers' provider, or SAML | None, also for a member of the group `Admin`. |
| By a remember-me cookie from a provider | None. A staff sign-in leaves no such cookie. |
| With a password, HTTP Basic or the container | As without the switch. This is the way in when the provider is down. |

Without them a session has what every signed-in person has. It loses membership of `Admin`, every grant of everything
whatever group it hangs on, the areas of the administration, and pages whose access rule names `Admin`. Other groups stay,
also those of `wikantik.access.privateClusters.viewers`. Everything is there again after a staff sign-in.

- The staff client must put `auth_time` into the ID token. Without it nobody administers through the provider, and the log
  says so.
- It holds from the moment of the restart that switches it on, also for people who are signed in by a remember-me cookie.

## Property reference

All properties live in `wikantik-custom.properties` (or
`ini/wikantik.properties`). Defaults are applied by `SSOConfig`.

### Core

| Property | Default | Notes |
|----------|---------|-------|
| `wikantik.sso.enabled` | `false` | Master switch. When `false`, no SSO clients are built. |
| `wikantik.sso.type` | `oidc` | `oidc`, `saml`, or `both`. |
| `wikantik.sso.autoProvision` | `true` | Create a local profile on first successful SSO login. |
| `wikantik.sso.identityClaim` | `sub` | IdP claim treated as the immutable account-link key. See [Identity binding](#identity-binding-and-account-linking). |
| `wikantik.sso.accountLinkClaim` | *(blank)* | Behind a broker: the claim that finds accounts made before the move. Blank: `identityClaim` itself. |
| `wikantik.baseURL` | — | Public HTTPS origin; the `/sso/callback` URL is derived from it. Required. |

### OIDC

Required when `type` is `oidc` or `both`. If any required property is missing,
the OIDC client is skipped and an error is logged (SSO does not fail closed —
other configured clients still load).

| Property | Default | Notes |
|----------|---------|-------|
| `wikantik.sso.oidc.discoveryUri` | — | Provider OpenID configuration document URL. **Required.** It and the token, key and user information addresses in the document must be `https`, or `http` to a private IP address, to a name without a dot, or to a name ending in `.lan`, `.internal`, `.local` or `.home.arpa`; `wikantik.sso.staff.discoveryUri` and a SAML metadata address too. Otherwise that sign-in is off and the log names the setting. |
| `wikantik.sso.oidc.clientId` | — | OAuth client ID from the provider console. **Required.** |
| `wikantik.sso.oidc.clientSecret` | — | OAuth client secret (sensitive — keep out of git). **Required.** |
| `wikantik.sso.oidc.scope` | `openid profile email` | Space-delimited scopes. |
| `wikantik.sso.oidc.idpHint` | *(blank)* | Behind a broker: the alias of the provider to go straight to, sent as `kc_idp_hint`. `google` also labels the button Google. |

Client authentication is always `client_secret_basic`; a provider whose discovery document does not list it is refused. Every request uses PKCE with `S256`.

### SAML 2.0

Required when `type` is `saml` or `both`. If `identityProviderMetadataPath` or
`serviceProviderEntityId` is missing, the SAML client is skipped and an error
is logged.

| Property | Default | Notes |
|----------|---------|-------|
| `wikantik.sso.saml.identityProviderMetadataPath` | — | Path/URL to the IdP metadata XML. **Required.** |
| `wikantik.sso.saml.serviceProviderEntityId` | — | SP entity ID. **Required.** |
| `wikantik.sso.saml.keystorePath` | — | JKS keystore for SP signing/encryption keys. |
| `wikantik.sso.saml.keystorePassword` | — | Keystore password (sensitive). |
| `wikantik.sso.saml.privateKeyPassword` | — | Private-key password (sensitive). |
| `wikantik.sso.saml.serviceProviderMetadataPath` | — | Optional writable path where the wiki writes its SP metadata (incl. the registered ACS URL) at the first sign-in, to register with the IdP. An existing file is used as it is; only a missing current ACS URL is added. Without it the SP metadata is held only in memory. |
| `wikantik.sso.saml.authnRequestBindingType` | HTTP-POST | **Set it: only HTTP-Redirect is supported** (`urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect`). Do not set HTTP-POST — the redirect servlet does not render a form-post AuthnRequest. |

With `type = saml` the Assertion Consumer Service (ACS) URL is registered as
exactly the `/sso/callback` URL. With `type = both` the OIDC and SAML clients
share that endpoint, so the ACS URL carries `?client_name=SAML2Client` and you
register that exact URL with the IdP.

The algorithm that signs a sign-in request follows from the key in the keystore: RSA-SHA256 for an RSA key, ECDSA-SHA256
for an EC key. If the wiki's own metadata file lists algorithms (`alg:SigningMethod`), the first one there that fits the
key is used instead.

IdP metadata that has passed its `validUntil` is not used: sign-ins fail until the provider or the file has a renewed
document. That one is picked up without a restart.

### Claim mapping

IdP claims are mapped to the local profile fields. Defaults suit a standard
OIDC IdP; Google needs `loginName` remapped to `email` (it sends no
`preferred_username`).

| Property | Default | Maps to |
|----------|---------|---------|
| `wikantik.sso.claimMapping.loginName` | `preferred_username` | Wiki login name |
| `wikantik.sso.claimMapping.fullName` | `name` | Display name (first sign-in only) |
| `wikantik.sso.claimMapping.email` | `email` | Email |

`SSOLoginModule` does not read `wikantik.sso.*` itself. It reads JAAS options
(`sso.claimLoginName`, `sso.claimFullName`, `sso.claimEmail`, `sso.identityClaim`,
`sso.accountLinkClaim`). When `wikantik.sso.enabled = true`, `DefaultAuthenticationManager.initSSOConfig`
copies the `wikantik.sso.claimMapping.*`, `wikantik.sso.identityClaim` and
`wikantik.sso.accountLinkClaim` values
into those options at startup, so you set them once under `wikantik.sso.*` and
need no extra step. If you set an option explicitly as
`wikantik.loginModule.options.sso.claimLoginName` (or `.sso.claimFullName`,
`.sso.claimEmail`, `.sso.identityClaim`), your explicit value wins over the
bridged one. A claim-mapping change takes effect after a restart. The
`claimMapping.*` keys are read by prefix and are not listed individually in
`wikantik.properties`; the defaults above are the built-in ones.

Claim values are sanitised before use: multi-valued claims are normalised to
their first scalar element, and a login name from the IdP is rejected when it is
blank, longer than 100 characters, or contains whitespace or control characters.
If the mapped claim is absent, the login name falls back to the profile's username
and then its id (for Google, the numeric `sub`).

### Display name at first sign-in

People are shown to each other by display name, never by login (with
`claimMapping.loginName = email` the login is an email address). When SSO creates an account
(`wikantik.sso.autoProvision`), its display name comes from the `fullName` claim (default
`name`) if the claim passes the display-name rules: 2 to 64 characters, no `@`, no control or
invisible formatting characters, not reserved, not another account's login, and not already
another account's display name (ignoring case). If the claim is taken, because another account
already has that display name or login, a number is added: `Jane Doe 2`, `Jane Doe 3`. If the
claim is missing or unusable (it is reserved, contains `@`, as an email address does, contains
a control or invisible formatting character, or is too short or too long) the account gets
the placeholder `Member N`, the lowest free N. The login or email is never used. SSO
provisioning does not fail on a name conflict; it logs the choice at INFO. The name is not
refreshed from the IdP on later sign-ins, so users change it themselves under **Preferences**.

## Identity binding and account linking

SSO links an IdP identity to a local account on the claim named by
`wikantik.sso.identityClaim` (default `sub`, the IdP's immutable subject).
Set it to `preferred_username` **only** to deliberately trust a mutable claim.

`SsoAccounts` looks for the account in this order:

1. **A known identity.** The table `sso_identity` holds, per issuer and subject, the
   account that person signed in to before. The account's own login name is used,
   whatever the login-name claim says now. A row counts only while the account's
   `sso.subject` is what it was when the row was made: changing or clearing it (SCIM
   `externalId` does) ends the link, and so does another value of `accountLinkClaim` in a
   later sign-in. OIDC only; SAML relies on step 2.
2. **A linked account.** `sso.subject` equals the person's subject and the login name
   matches; or, with `accountLinkClaim` set, `sso.subject` equals that claim's value,
   under any login name. The link claim applies to OIDC only.
3. **A new account**, when the login name is free. If it cannot be created, the sign-in is
   refused.

An error while reading accounts refuses the sign-in; it never counts as "no account".

- Auto-provisioned profiles are stamped with an `sso.subject` marker attribute: the
  value of `accountLinkClaim` when that is set and present, else the subject.
- **SSO never adopts a pre-existing non-SSO-linked local account of the same
  name.** A name collision against an account without a matching `sso.subject`
  marker **fails closed** (login is refused) rather than silently taking over
  the account.
- Concurrent first-login provisioning is idempotent.

### Refused sign-ins

The provider accepted the person and the wiki did not. Nobody is signed in, the login
page says why, and "Use a different account" (or the provider's button) ends the
provider's session too and goes on to its account chooser (`prompt=select_account`).

| `/login?error=` | Meaning |
|---|---|
| `sso_account_exists` | The login name belongs to an account that is not linked to this person, typically a password account. |
| `sso_account_locked` | The person's account is locked or deactivated. |
| `sso_refused` | Several accounts carry the same `sso.subject` (the log names them), the provider sent no usable login name, or no account could be created, for example because a deleted account had that login name. |

## Signing out

Signing out ends the wiki's session and its remember-me cookie. If the reader signed in
through an OIDC provider that has an `end_session_endpoint` (Keycloak does, Google does
not), the answer of `POST /api/auth/logout` also carries `signOutUrl` and the page goes
there, which ends the provider's session and returns to the front page. Otherwise the next
sign-in would let the same person straight back in. The address carries the ID token of the
sign-in, so that the provider asks no question. The remember-me record keeps a copy
(`login_token.sso_id_token`; not for a provider without that endpoint) for the session that
is restored after a restart or an idle hour. With a record from before that column Keycloak
asks the person to confirm; such records are gone after
`wikantik.cookieAuthentication.ssoExpiryHours`. Google's own session is never ended. While
the provider is down, or when `wikantik.baseURL` is not an absolute address, only the wiki's
session ends.

### When the reader signs out somewhere else

A provider that supports OpenID Connect Back-Channel Logout (Keycloak does, Google does
not) calls `POST /sso/backchannel` when a session ends there, for example because the
reader signed out of another site. The wiki then ends every browser session that came from
that provider session and deletes its remember-me records, so no cookie signs the reader
back in. Other browsers of the same reader stay signed in, unless the provider names only
the person and no session: then all of them end. Password and SAML sign-ins are not
affected.

The call comes from the provider's server, so it carries no cookie and no CSRF token. Its
signed `logout_token` is checked against the provider's published keys, the issuer, the
client id and its age (5 minutes at most, so both clocks must be right).

| Answer | Meaning |
|--------|---------|
| 200 | Accepted, also when nobody was signed in from that session. |
| 400 | No valid token. The log says why: at `WARN` when the provider did sign it or its keys could not be fetched, otherwise at `DEBUG`. |
| 404 | Single sign-on is off, or no OIDC provider is configured. |
| 405 | Not a `POST`. |
| 500 | The sessions ended, but the remember-me records could not be deleted. They work until they expire. |

- Point the provider at this address, not at `/sso/callback`. A sign-out message that arrives there, OIDC or SAML, is
  answered and makes the wiki forget what the provider said about the person, but leaves the wiki's session signed in.
- The provider's server must reach the address. A proxy or bot check in front of the wiki
  must not challenge it.
- Remember-me cookies issued before the upgrade that added this do not know their provider
  session. They work until they expire (`wikantik.cookieAuthentication.ssoExpiryHours`).
- The wiki keeps its browser sessions in memory, so with several nodes serving readers at
  once only the node that gets the call ends them. The remember-me records are shared. A
  blue/green pair is not affected: one side serves everybody.

## Security behaviour

- **Session fixation defense.** A successful SSO login rotates the HTTP session.
- **CSRF.** The SAML HTTP-POST `/sso/callback` is exempt from the CSRF
  synchronizer-token filter — the IdP-signed assertion is its own CSRF defense.
  `/sso/backchannel` is exempt for the same reason: the provider signs the logout token.
  OIDC uses the standard authorization-code flow.
- **Failure handling.** SSO failures redirect to the `/login` SPA route with an
  `?error=<code>` parameter that `LoginPage` surfaces. `/login` is dual-registered
  (in `WikiFilters` and `SpaRoutes.SPA_EXACT`) so it renders rather than 404s.

## Container / Docker configuration

In Docker deployments, the entrypoint injects SSO properties from
`WIKANTIK_SSO_*` environment variables (set in `.env.prod`, never in git). See
`.env.example` and `docker/entrypoint.sh`.

| Environment variable | Property |
|----------------------|----------|
| `WIKANTIK_SSO_ENABLED` | `wikantik.sso.enabled` |
| `WIKANTIK_SSO_TYPE` | `wikantik.sso.type` |
| `WIKANTIK_SSO_OIDC_DISCOVERY_URI` | `wikantik.sso.oidc.discoveryUri` |
| `WIKANTIK_SSO_OIDC_CLIENT_ID` | `wikantik.sso.oidc.clientId` |
| `WIKANTIK_SSO_OIDC_CLIENT_SECRET` | `wikantik.sso.oidc.clientSecret` |
| `WIKANTIK_SSO_OIDC_SCOPE` | `wikantik.sso.oidc.scope` |
| `WIKANTIK_SSO_IDENTITY_CLAIM` | `wikantik.sso.identityClaim` |
| `WIKANTIK_SSO_OIDC_IDP_HINT` | `wikantik.sso.oidc.idpHint` |
| `WIKANTIK_SSO_ACCOUNT_LINK_CLAIM` | `wikantik.sso.accountLinkClaim` |
| `WIKANTIK_SSO_STAFF_ENABLED`, `_DISCOVERY_URI`, `_CLIENT_ID`, `_CLIENT_SECRET`, `_SCOPE`, `_ACCOUNT_LINK_CLAIM`, `_ADMINISTRATION_HOURS` | `wikantik.sso.staff.enabled`, `.discoveryUri`, `.clientId`, `.clientSecret`, `.scope`, `.accountLinkClaim`, `.administrationHours` |
| `WIKANTIK_SSO_AUTO_PROVISION` | `wikantik.sso.autoProvision` |
| `WIKANTIK_SSO_CLAIM_LOGIN_NAME` | `wikantik.sso.claimMapping.loginName` |
| `WIKANTIK_SSO_CLAIM_FULL_NAME` | `wikantik.sso.claimMapping.fullName` |
| `WIKANTIK_SSO_CLAIM_EMAIL` | `wikantik.sso.claimMapping.email` |

The container block is OIDC-oriented: it skips entirely unless
`WIKANTIK_SSO_ENABLED=true`, and the SAML properties are **not** passed through
the entrypoint. For SAML in a container, mount a `wikantik-custom.properties`
fragment with the `wikantik.sso.saml.*` keys, or extend `docker/entrypoint.sh`.

The redirect URI registered with the provider must be
`WIKANTIK_BASE_URL` + `/sso/callback`, so `WIKANTIK_BASE_URL` must be the public
HTTPS origin (Google SSO is live in production behind cloudflared at
`wiki.wikantik.com` via this mechanism).

## Troubleshooting

| Symptom | Likely cause |
|---------|--------------|
| `redirect_uri_mismatch` from the IdP | Registered redirect URI ≠ `baseURL` + `/sso/callback`, or `wikantik.baseURL` unset/incorrect. |
| Login succeeds but the wiki login name is the numeric `sub` | `claimMapping.loginName` not mapped to `email` for a provider (e.g. Google) that omits `preferred_username`. |
| Every reader is refused with `sso_account_exists` after moving to a broker | `wikantik.sso.accountLinkClaim` is unset, or the broker does not put that claim in the ID token. |
| The provider shows an error page after signing out | `wikantik.baseURL` + `/` is not registered as a post-logout redirect URI. |
| SSO login refused for a known user | Name collides with a non-SSO local account lacking the `sso.subject` marker — fail-closed by design. Link or rename the local account. |
| SAML assertion rejected on `Destination` mismatch | ACS URL / `serviceProviderMetadataPath` not aligned with the public callback URL; confirm HTTP-Redirect binding. |
| Mapped claims appear ignored | `wikantik.sso.enabled` is not `true` (the bridge runs only then), a `wikantik.loginModule.options.sso.*` override is set, or the wiki was not restarted after the change. |
| Server starts fine, but every SSO login redirects to `sso_unavailable` — and the boot log has a line like `OIDC discovery self-check FAILED for <uri> after 3 attempts: ... — the identity provider was UNREACHABLE from this host on every attempt (check outbound network egress / DNS / TLS)` (or the "reachable but did not return its discovery document" / "not a valid OIDC discovery document" variants) | `OidcDiscoverySelfCheck` probes the OIDC discovery URL at startup, on a background daemon thread (up to 3 attempts, 2 seconds apart, 10-second timeout each) — it never blocks or fails boot, it only logs, and only when every attempt has failed. The sign-in itself fetches discovery **lazily** on the first `/sso/login` request and caches it, so without this log line a lost egress path (firewall, DNS, proxy) looks like the app started healthy and only breaks when a user actually tries to log in. Fix egress/DNS/TLS to the discovery URL; the next sign-in then tries again, no restart needed. A corrected `wikantik.sso.oidc.discoveryUri` takes effect after a restart. |
