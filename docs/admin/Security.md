# Security Model and Hardening

This page is for administrators who deploy and operate Wikantik. It describes how
users authenticate, how access is authorised, which protections are on by default, and
which settings can weaken them. It states what the code does today; each section names
the class or property that enforces it. To report a vulnerability, see the
[security policy](../../SECURITY.md) instead. Deep references are linked from each
section.

## Authenticate users

Wikantik authenticates through JAAS. The default login module is
`com.wikantik.auth.login.UserDatabaseLoginModule` (`wikantik.loginModule.class`), which
checks the supplied password against the PostgreSQL-backed user database (see
[PostgreSQL.md](PostgreSQL.md)). New passwords are hashed with bcrypt.

| Method | How it works | Reference |
|---|---|---|
| Database accounts (default) | `UserDatabaseLoginModule` against the `users` table; the React login page posts credentials | [PostgreSQL.md](PostgreSQL.md) |
| HTTP Basic | `BasicAuthFilter` turns an `Authorization: Basic` header on `/api/*` and `/admin/*` into a real login, for scripts and CI | this page |
| Servlet-container auth | credentials supplied by the container (`getUserPrincipal`) are always picked up; to make users log in through the container, add your own `<security-constraint>` (with an `<auth-constraint>` role), `<login-config>` and `<security-role>` elements to `web.xml`. The shipped file has no commented-out block to enable: its only `<security-constraint>` is the TLS `transport-guarantee` (`NONE`; set `CONFIDENTIAL` for production) | `wikantik.properties` (authentication section) |
| Single sign-on | OpenID Connect and SAML 2.0 through pac4j, alongside local login | [SingleSignOn.md](SingleSignOn.md) |
| IdP provisioning | SCIM 2.0 server at `/scim/v2/*` for onboarding and offboarding | [ScimProvisioning.md](ScimProvisioning.md) |
| Custom JAAS module | set `wikantik.loginModule.class` to your own `LoginModule` (zero-argument constructor); options go in `wikantik.loginModule.options.*` | `wikantik.properties` |

Wikantik ships no LDAP login module. To authenticate against LDAP, supply a JAAS
`LoginModule` through `wikantik.loginModule.class`, or put an LDAP-capable IdP in front
of Wikantik and use SSO.

### SSO identity binding

SSO links a login to a local account through `wikantik.sso.identityClaim` (default
`sub`). Set it to `preferred_username` only if your IdP keeps that claim stable and
unique, because it is mutable at most IdPs. SSO never adopts a pre-existing local
account of the same name that was not created by SSO; a name collision without a
matching marker fails closed. Configuration detail is in [SingleSignOn.md](SingleSignOn.md).

### Sessions and the remember-me cookie

- The session cookie (`JSESSIONID`) must be issued with `SameSite=Lax`. The Tomcat
  context template sets `<CookieProcessor sameSiteCookies="lax" />`
  (`Tomcat-context.xml.template`). A `Strict` or missing attribute makes browsers
  withhold the cookie on top-level navigations, so users look randomly logged out.
  `SessionCookiePolicyFilter` logs an `ERROR` (rate-limited) when it sees the broken
  policy; it never changes the response.
- `web.xml` marks `JSESSIONID` `HttpOnly` and cookie-only (no URL rewriting) but
  deliberately does **not** set `Secure`, because the right value depends on topology.
  `Secure` therefore depends on Tomcat knowing the request was HTTPS: either TLS reaches
  Tomcat directly, or a TLS-terminating proxy sends `X-Forwarded-Proto: https` and the
  `RemoteIpValve` is configured with `protocolHeader="X-Forwarded-Proto"` (the
  comment in `web.xml` shows the valve and cookie processor). Without that, the session
  cookie is issued without `Secure`.
- `wikantik.cookieAuthentication` (default `false`) turns on remember-me. A successful
  password login then also issues a `WikantikUID` cookie that is `HttpOnly`,
  `SameSite=Lax`, `Secure` on HTTPS, and holds an opaque, server-validated token.
  `RememberMeAuthFilter` uses it to re-establish the session after a restart or
  timeout. `wikantik.cookieAuthentication.expiry` sets the lifetime in days (default
  14); use does not extend it. The token-to-user mapping is the database table
  `login_token` (only a hash of each token is stored), so a restart or a second
  container keeps readers signed in; restrict database access accordingly. Records
  left in `$wikantik.workDir/logincookies` are imported once on upgrade.
- SSO users get a remember-me cookie too when `wikantik.cookieAuthentication` is on: a
  successful OIDC or SAML callback issues a `WikantikUID` cookie (record origin `sso`)
  that lives `wikantik.cookieAuthentication.ssoExpiryHours` hours (default 12; `0` turns
  it off). The life is fixed, and use does not extend it, so an SSO user stays signed in
  across a restart or an idle session for up to `ssoExpiryHours` hours (12 by default) and then returns to the
  identity provider. The callback holds the landing redirect until the cookie is set.
- A user whose password was reset or created by an admin can be forced to change it;
  `MustChangePasswordFilter` enforces that before other `/api/*` and `/admin/*` calls.

### Password policy

`PasswordValidator` follows NIST 800-63B: length over composition rules, plus a
blocklist.

| Property | Default | Effect |
|---|---|---|
| `wikantik.password.minLength` | `8` | shortest accepted password |
| `wikantik.password.maxLength` | `128` | longest accepted password |
| `wikantik.password.blocklist.enabled` | `true` | reject passwords on the bundled common-password list (case-insensitive) |
| `wikantik.login.throttling` | `true` | slow repeated failed logins per account |

Deactivating an account locks it out of password and remember-me login.

## Authorise access

Authorisation combines three layers: policy grants for what a role may do, groups for
who holds the role, and page ACLs that narrow access to individual pages.

### Policy grants

Default permissions for each role are rows in the `policy_grants` table
(`principal_type`, `principal_name`, `permission_type`, `target`, `actions`). Manage
them at **Admin → Security** (`/admin/security`), backed by `/admin/policy`. The
migration `V003__policy_grants.sql` seeds the baseline:

| Role | Seeded permissions |
|---|---|
| `All` | view any page; edit own preferences and profile; log in |
| `Authenticated` | modify and rename pages; create pages and groups; export the vault (`V060__wiki_export_permission.sql` added `export`); view groups; edit groups they belong to |
| `Asserted` | view groups |
| `Admin` | `AllPermission` (`V043__admin_allpermission_canonical.sql` collapsed the older page and wiki wildcard rows into a single `all` row) |

Permission types are `page`, `wiki`, `group`, `admin` and `all`. Page permissions are
`view`, `comment`, `edit`, `modify`, `upload`, `rename`, `delete`; wiki permissions are
`createPages`, `createGroups`, `export`, `editPreferences`, `editProfile`, `login`. Always change
grants through the admin UI or `/admin/policy`, because the policy is cached and only
the API refreshes it. The file-based `WEB-INF/wikantik.policy` applies only when no
`wikantik.datasource` is configured; if a datasource is configured but the database policy
cannot be initialised, startup fails with a `WikiException` rather than falling back to the
file.

Two rules in `DatabasePolicy` matter when you edit grants:

- A grant whose `target` is `*` and whose `actions` is `*` is converted to
  `AllPermission` **whatever its permission type**. A `page` or `wiki` grant of `*`/`*`
  to a role makes that role a full administrator, so do not create one unless you mean
  it. Use permission type `all` to say so explicitly. A wildcard action on a specific
  target is malformed and is skipped with a warning.
- Grants match by principal **type**. `role` and `group` rows match role and group
  principals (they are interchangeable, which is how the seeded `role Admin` row applies
  to the `Admin` wiki group and to a container role named `Admin`). `user` rows match
  only the session's login name; a full name, wiki name or role never matches a `user`
  row. A row with any other `principal_type` is skipped with a warning. Enter the login
  name when you add a user grant.

### Who counts as an administrator

`/admin/*` is protected by `AdminAuthFilter`. A request passes when the session holds
`AllPermission` or a scoped `admin` grant for the area it targets. `AllPermission`
comes from the `Admin` **group**: membership of the `Admin` group (the `groups` and
`group_members` tables) is what makes an account an administrator. A row in the `roles`
table alone is **not** enough: such an account authenticates but receives HTTP 403 on
`/admin/*`. The tell is that a wrong password returns 401 and a correct one returns 403.

Add an administrator through the API so the in-memory group cache updates. `PUT`
**replaces** the member list, so read it first:

```bash
curl -u admin:... http://localhost:8080/admin/groups/Admin
curl -u admin:... -X PUT -H 'Content-Type: application/json' \
     -d '{"members":["existing1","existing2","new-admin"]}' \
     http://localhost:8080/admin/groups/Admin
```

Whatever can write the `Admin` group can create administrators: the group editor and
`PUT /admin/groups/Admin` above. SCIM cannot — it refuses every write to the `Admin` group
with `403` (see [ScimProvisioning.md](ScimProvisioning.md)). Releases up to and including
2.4.56 lacked that guard, so on those versions the SCIM bearer token is an
administrator-equivalent credential.

Other behaviour of `AdminAuthFilter`:

- A browser navigation (GET with `Accept: text/html`) to an `/admin/*` route skips the
  check so the React shell can load and send the user to the login page. JSON and XHR
  calls always go through the check. A path containing a dot that is not `.html` is
  never treated as a navigation, so it cannot skip authentication and still reach a
  servlet.
- The SPA's `AdminLayout` also redirects a signed-in user without the `Admin` role to
  `/wiki/Main`; this is a convenience, and the server-side filter is the control.

### Scoped admin access

`/admin/*` spans many functional areas behind one `AllPermission` check, so any
credential that reaches one reaches all of them, including `apikeys`, `policy` and
`connector-credentials`. To grant one area only, create a policy grant with permission
type `admin`, `target` set to the first path segment after `/admin/`, and action
`access`:

```json
{"principalType":"user","principalName":"shipper-account","permissionType":"admin",
 "target":"insights","actions":"access"}
```

Post it to `/admin/policy` (not raw SQL). `AdminAuthFilter` derives the area from the
request path, so a new endpoint gets its own area that nobody holds a grant for and
keeps requiring `AllPermission`. A bare `/admin` or a segment containing `..` or `:`
never matches an area grant. `AllPermission` implies every area grant, so existing
administrators are unaffected. The content-intelligence shipper uses this; see
[ContentIntelligence.md](ContentIntelligence.md).

### Private clusters

`wikantik.access.privateClusters` lists cluster paths whose pages only administrators and the groups in
`wikantik.access.privateClusters.viewers` may see or touch, for every action and on every surface: pages, raw
content, search, sitemap, feeds, the change feed, the Page Graph, ontology/SPARQL, bundles, briefings and the
knowledge MCP. One gate (`PrivateClusterGate`, inside `DefaultAuthorizationManager`) enforces it, and a page's own
ACL can only narrow access further. The admin MCP bypasses it by design. Both settings ship blank. Changing them
needs a restart and an ontology rebuild; the runbook is
[WikantikOperations section 1.12](WikantikOperations.md#112-private-clusters).

### Page ACLs

A page can restrict itself with inline ACL markup in its body:

```text
[{ALLOW view Admin}]
[{ALLOW edit Admin,Editors}]
```

Principals after the permission are comma-separated. Pages shipped in
`wikantik-wikipages` write the directive with a trailing `()`, for example
`[{ALLOW edit Admin}]()`; the ACL itself is read from the `[{ALLOW ...}]` part
(`DefaultAclManager.ACL_REGEX`).

When a page carries an ACL, a user needs both the matching role or group grant and an
ACL entry that names one of their principals. REST endpoints under `/api/*` enforce
ACLs through `RestServletBase.checkPagePermission()`, and `/wiki/{slug}?format=md|json`
hides restricted pages with a 404.

The directives name people by login, so their text is visible only to those who may change
the page. The page API (`GET /api/pages/{name}`, old versions included), `?format=md|json`,
the diff endpoint, the Obsidian export and `/tools/get_page` remove every `[{ALLOW ...}]` and
`[{DENY ...}]` directive from the text they return to a caller without `edit` on the page. The
agent projection (`/api/pages/for-agent/{id}`, `get_page_for_agent`), `read_pages` on the
knowledge MCP and briefings never return them to anyone. Chunking and the Lucene content field
never contain them either, so search results, bundles and retrieval never quote them. Editors
and administrators see the directives as written in the page API and the editor, and ACL
evaluation is unchanged. Name groups rather than people in ACLs where you can: a login named in
an ACL is still visible to everyone who can edit that page.

### Use login names in groups and ACLs

Identify people by **login name** everywhere access is decided.

- **Group members must be login names.** Membership is established only by a session's
  login name, so a member listed by full name or wiki name never matches. The group
  editor (`PUT /admin/groups/{name}`, **Admin → Security → Groups**) rejects any member
  that is not an existing login name with a `400` that names the bad entries. SCIM
  group sync already maps users to login names.
- **Write page ACLs with login names.** A user entry in an ACL is a login name and matches
  only the session whose login is exactly that name. Full and wiki names are editable
  profile data, so an entry naming one grants nobody, not even its holder: otherwise anyone
  could take the name and gain the entry. A name that no account has as its login still
  matches a user your web container authenticates under exactly that login without a wiki
  profile. Roles and groups are matched by name as before.
- **Display names are unique and cannot impersonate a login, role or group.** A display
  name (`users.full_name`) is required and 2 to 64 characters long after trimming. It has no
  control characters, no invisible formatting characters (zero-width joiners, bidirectional
  overrides) and no `@`. It must not be reserved (it equals a built-in role, `Admin`, a role
  or group named in a policy grant, or an existing group), must not equal another account's
  login name, and must not already be another account's display name, ignoring case,
  surrounding whitespace and runs of whitespace. The rules run when a name is set or changed.
  `PUT /api/auth/profile` and `/admin/users` (create and update; create requires a display
  name) refuse a malformed or reserved name with `400` and a name that is taken with `409`,
  each with the reason. SCIM answers `409` `uniqueness` for a taken name and `400` `invalidValue` for a
  malformed or reserved one, without saving (see [ScimProvisioning.md](ScimProvisioning.md)). The
  application checks uniqueness; there is no database index (migrations run on every container start
  and an index would fail on existing duplicates), so two saves racing for the same name can both
  succeed. Wiki names stay unique too: a clash gets a numbered wiki name (`JohnSmith2`), stored and
  read back as is. A save that still collides with another account's login or wiki name is refused
  with a generic message (`409` on SCIM; `400` on `/admin/users` and `PUT /api/auth/profile`); SCIM
  `POST /Groups` returns `409` for a group name that is an account's login, full or wiki name. SSO
  auto-provisioning never fails on a name and never uses the email address as one: it takes the
  IdP's name claim when it passes the rules, adds a number ("Jane Doe 2") when taken, and falls
  back to "Member N" (see [SingleSignOn.md](SingleSignOn.md)). A name is re-checked only when it
  changes, so an account that predates these rules can still save the rest of its profile.
  `bin/db/one-shots/dedupe_display_names.sh` renames older duplicates once and gives any
  account that has no stored user id one (see [WikantikOperations.md](WikantikOperations.md)).

### Who can see login names

People are shown to each other by **display name**. A login name is private: with Google
sign-in it is the user's email address. Only three things see one: the account's owner (on
the Preferences page), administrators on `/admin/*`, and the admin MCP server, which is
administrator-equivalent. The one exception is a login written into a page's access rules:
anyone who can edit that page sees those lines (see [Page ACLs](#page-acls)), which is why
you should name groups there instead of people.

- **Stored by login, shown by name.** Version authors, comments, mentions, page owners,
  group members and ACLs are stored by login, which never changes. Every other surface
  resolves the stored value through `PublicIdentity` as it answers: the page, list, history,
  recent-changes and search APIs, the for-agent projection, comment threads, mentions and the
  mention picker, `/feed.xml` and `/api/recent-articles`, the knowledge MCP, `/tools/*`, the
  server-rendered page and its data island, and the public ontology (`dct:creator`). A rename therefore applies to every attribution at
  once: saving a profile drops the cached name, and `PublicIdentity` expires its cache after
  60 seconds anyway. Two values are copied when a page is indexed or projected, so they follow a
  rename only when the page is next saved or the indexes and the ontology are rebuilt: the
  author field of the search index and the ontology's `dct:creator`. A stored value that is not a login (a name
  recorded before 2.4.58, an agent label) is shown as written, except an email address, which
  is shown as "unknown contributor".
- **Page access rules** are removed from text returned to anyone who cannot edit the page,
  and from everything indexed; see [Page ACLs](#page-acls).
- **Free text is shown as written.** An editor who types an email address into a page body
  or a change note has published it. The `author:` and `verified_by:` frontmatter fields are
  the exception: a login there is shown as the account's display name, and an email address
  that is no account as "unknown contributor". The change note `mark_page_verified` records,
  `verified by <login>`, likewise names the verifier by display name wherever history is shown.
- **Filtering by author** (`list_pages`, `retrieve_context`) matches the name readers see,
  ignoring case, never the stored login, so it cannot confirm who wrote a page by login or
  email address.

### Page ownership and the audit trail

Page ownership is covered in [PageOwnership.md](PageOwnership.md). Authentication,
authorisation, content and admin events go to a tamper-evident hash-chained log; see
[AuditLog.md](AuditLog.md) and **Admin → Audit** (`/admin/audit`).

## Upgrading to 2.4.53: authorization checks

Release 2.4.53 matches group members, user policy grants and ACL names by login name.
Run these read-only queries against the wiki database **before** you deploy, so that
nothing silently stops matching. The upgrade changes no data.

Group members that are not login names. Fix each by replacing the member with the login
name, using the group editor or `PUT /admin/groups/{name}`. Check the `Admin` group first:
an administrator listed by full name no longer counts as a member after the upgrade.
After the upgrade, startup logs one `WARN` (logger `GroupMemberLoginCheck`) listing such members,
and an `ERROR` naming any in the `Admin` group, until they are fixed.

```sql
SELECT gm.name, gm.member
  FROM group_members gm
 WHERE NOT EXISTS (SELECT 1 FROM users u WHERE u.login_name = gm.member)
 ORDER BY gm.name, gm.member;

-- the login name each one should become
SELECT gm.name, gm.member, u.login_name
  FROM group_members gm
  JOIN users u ON gm.member IN (u.full_name, u.wiki_name)
 WHERE gm.member <> u.login_name;
```

User-typed policy grants whose principal is not a login name. Such a row grants nothing
after the upgrade; re-create it with the login name at `/admin/security`. The type is
read trimmed and case-insensitively; rows with any type other than `role`, `group` or
`user` are skipped with a warning, so look for those too.

```sql
SELECT p.*
  FROM policy_grants p
 WHERE lower(trim(p.principal_type)) = 'user'
   AND NOT EXISTS (SELECT 1 FROM users u WHERE u.login_name = p.principal_name);

SELECT * FROM policy_grants
 WHERE lower(trim(principal_type)) NOT IN ('role', 'group', 'user');
```

Role- or group-typed grants that name a user. Before 2.4.53 a grant matched on the
principal name alone, so a `role` or `group` row naming a user's login, full name or
wiki name granted that user. After the upgrade such a row matches only a role or group
of that name, so the user loses the permission. `/admin/security` offers `role` as the
default type, so check for these rows. Change each one to type `user` with the login
name shown in `grant_to_login`:

```sql
SELECT p.id, p.principal_type, p.principal_name, p.permission_type, p.target, p.actions,
       u.login_name AS grant_to_login
  FROM policy_grants p
  JOIN users u ON p.principal_name IN (u.login_name, u.full_name, u.wiki_name)
 WHERE lower(trim(p.principal_type)) IN ('role', 'group')
   AND p.principal_name NOT IN ('All', 'Anonymous', 'Asserted', 'Authenticated')
   AND NOT EXISTS (SELECT 1 FROM groups g WHERE g.name = p.principal_name)
 ORDER BY p.id;
```

The query cannot see roles that the web container grants (the `<security-role>` names in
`web.xml`, used with container authentication). If a reported row names such a role, it
still works for members of that role; leave it, and add a separate `user` row only if the
named user relied on it.

Display-name collisions. These accounts keep working, and an ACL or session no longer
resolves through the colliding name. Renaming an account whose full or wiki name equals
another account's login removes the ambiguity. In 2.4.53 a shared full name was allowed and
needed no change, but an ACL that names it by full name is ambiguous, so use login names
there. (Since 2.4.58 display names are unique: a shared one is refused on save, and
`bin/db/one-shots/dedupe_display_names.sh` renames the existing duplicates once; see
[Use login names in groups and ACLs](#use-login-names-in-groups-and-acls).)

```sql
-- a full or wiki name that equals another account's login name
SELECT a.login_name, a.full_name, a.wiki_name, b.login_name AS shadowed_login
  FROM users a
  JOIN users b ON b.login_name IN (a.full_name, a.wiki_name) AND a.login_name <> b.login_name;

-- accounts that share a full name
SELECT full_name, array_agg(login_name)
  FROM users
 WHERE full_name IS NOT NULL AND trim(full_name) <> ''
 GROUP BY full_name HAVING count(*) > 1;

-- full or wiki names equal (ignoring case) to a built-in role, a group, or a role/group grant
SELECT u.login_name, u.full_name, u.wiki_name
  FROM users u
 WHERE EXISTS (SELECT 1
                 FROM (VALUES ('admin'), ('all'), ('anonymous'), ('asserted'), ('authenticated')
                       UNION SELECT lower(name) FROM groups
                       UNION SELECT lower(principal_name) FROM policy_grants
                              WHERE lower(trim(principal_type)) IN ('role', 'group')) AS r(n)
                WHERE r.n IN (lower(trim(u.full_name)), lower(trim(u.wiki_name))));
```

Page ACLs that name people by display name. ACLs live in page bodies, so no query finds
them. After the upgrade an ACL user entry grants only when it identifies exactly one
account, and then only that account's login: an entry naming a full or wiki name that
several accounts share stops granting, and an entry naming a name no account holds
matches only a container-authenticated login of exactly that name. Search your page store
for `[{ALLOW` and replace display names with login names:

```bash
grep -rn --include='*.md' '\[{ALLOW' /path/to/page-store
```

Also review active `mcp`, `mcp_admin` and `all` API keys that users created for themselves, because
non-administrators can no longer mint them (see [ApiKeys.md](ApiKeys.md)). Revoke any you
do not want through `/admin/apikeys`:

```sql
SELECT k.id, k.principal_login, k.label, k.scope, k.created_at, k.last_used_at
  FROM api_keys k
 WHERE k.revoked_at IS NULL
   AND k.scope IN ('mcp', 'mcp_admin', 'all')
   AND k.created_by = k.principal_login
   AND NOT EXISTS (SELECT 1 FROM group_members gm
                    WHERE gm.name = 'Admin' AND gm.member = k.principal_login)
 ORDER BY k.created_at;
```

This last query does not see administrators whose rights come from a custom `AllPermission`
policy grant to some other group, so compare it with `/admin/security`.

## Bootstrap admin override

`wikantik.admin.bootstrap` names a login that gets `AllPermission` regardless of database
grants. It exists only to recover access to a fresh or locked-out installation. The
override applies only to a session that **authenticated** with that login name. An
asserted ("remembered name") identity never qualifies, however it was obtained.

| Property | Default | Meaning |
|---|---|---|
| `wikantik.admin.bootstrap` | blank | login name of the bootstrap admin; blank means no override |
| `wikantik.admin.bootstrap.maxAgeSeconds` | blank (86400, 24 hours) | how long the override lasts after server start |

While it is active, startup logs a `CRITICAL: BOOTSTRAP ADMIN OVERRIDE IS ACTIVE` error
with the expiry. Remove the property once a real administrator works; do not leave it
set in production.

### Asserted identities

With `wikantik.cookieAssertions` (default `true`), a visitor who has not logged in can
"assert" a name through a cookie. The session then gets the `Asserted` role instead of
`Authenticated`. This is the old wiki convenience of remembering who you say you are; it
is not authentication and the property file itself calls it unsafe. An asserted session
holds only what the `Asserted` and `All` policy grants give it. By default that is
viewing groups (`Asserted`) plus the `All` grants: view any page, `editPreferences`,
`editProfile` and `login` (`V003__policy_grants.sql`). It never receives authenticated rights such as the bootstrap
override. Set `wikantik.cookieAssertions=false` if you do not want the feature.

## Control agent and API access

### API keys and agent access

API keys are SHA-256 hashed; only the hash is stored and the plaintext is shown once.
`ApiKeyService.Scope` has four values:

| Scope | Wire value | Reaches |
|---|---|---|
| `MCP_READ` | `mcp_read` | `/knowledge-mcp` only (read-only) |
| `MCP_ADMIN` | `mcp_admin` | `/wikantik-admin-mcp` and `/knowledge-mcp` (full admin) |
| `TOOLS` | `tools` | `/tools/*` only |
| `ALL` | `all` | every key-protected surface; the default when an administrator's `POST` omits `scope` (a non-admin self-service `POST` defaults to `mcp_read`) |

The MCP scopes are a rank hierarchy (`mcp_read` is contained in `mcp_admin`); `tools` is
separate. Before 2.4.54 the full-admin scope was named `mcp`; that name is still accepted as an
alias and keys stored under it remain full-admin (see
[Legacy `mcp` scope name](ApiKeys.md#legacy-mcp-scope-name)).
Prefer the narrowest scope. Non-administrators can self-mint only `tools`, `mcp_read` and
`work` keys; `mcp_admin` and `all` keys are issued by an administrator at `/admin/apikeys`. A work agent does not use an API key at all: it has its own token (it starts with `wka_`), issued when the agent is registered at `/work/agents` and never listed, rotated or revoked on the key pages. A key with the `work` scope is an ordinary personal key that acts as its owner. The `/api/*` REST surface uses session or Basic
authentication and does not accept API keys.

`/knowledge-mcp` and the other MCP and tools endpoints also fail closed. If there is no
DB-backed API key service (no datasource), no CIDR allowlist (`mcp.access.allowedCidrs`,
`tools.access.allowedCidrs`) and `allowUnrestricted` is not `true`, they answer 503 to
everything. Otherwise a request needs a key whose scope covers the endpoint (a key with
the wrong scope, or no valid key, gets 403) or a source address inside the allowlist. Each
has its own per-client limiter (`mcp.ratelimit.*`, `tools.ratelimit.*`). Details:
[ApiKeys.md](ApiKeys.md), [McpAgents.md](McpAgents.md).


**Deployments and the deploy gate.** Who may approve a deployment is the product's deploy gate, not an item's autonomy level: under the default `human` gate only a wiki administrator, or a person who leads every project the deployment carries an item from, may approve, and an agent can only request. A deployment is visible only through the items it carries, so a member of one carried project sees that project's items and no count of the rest. `bin/work-deploy-gate.sh` needs a credential that can see the deployment: use a dedicated work agent's token (or a `work` API key) held by the deploy host, pass it in `WORK_API_TOKEN`, and never put it on a command line; the script sends it as a header and never prints it. The check is opt-in (`WORK_DEPLOYMENT_ID`), it asks about the version actually being shipped (not one the operator names), and it treats every answer but an explicit approval for that exact version and environment as a refusal. "Done means in production" counts only a verified deployment to `production`, verified after the item's last merged change, and taking an item out from under such an epic takes a project lead. Under an `agent` gate an agent can request, approve, run and verify with its own evidence: choose that gate only for products where that is intended. Evidence attached to a deployment is stored and shown as plain text.

### Rate limiting

`RateLimitFilter` limits requests per client IP on a sliding window. It runs on
`/api/*`, `/id/*`, `/export/*` and `/sparql`, after request metrics and before the
authentication filters. It has three tiers:

| Tier | Paths | Per-client limit | Global limit |
|---|---|---|---|
| default | everything the filter maps | 25 requests per second | none (concurrency is bounded by `BackpressureFilter`) |
| expensive | prefixes `/api/bundle`, `/api/search`, `/sparql` | 3 requests per second | 10 requests per second across all clients |
| session | prefix `/api/collab/` (long-poll collaborative editing); requests carrying an `Authorization` header are never session-tier | 100 requests per second | none |

Exempt from limiting: loopback callers (IPv4 and IPv6), any IPv4 CIDR in the exempt
list, and the exact path `/api/health`. The client IP is `getRemoteAddr()`, which is
the real client only if Tomcat's `RemoteIpValve` is configured to read the header your
proxy sets: `CF-Connecting-IP` behind Cloudflare, the deploy-local template hard-codes it,
and Docker deployments set it with `PROXY_REMOTE_IP_HEADER` (see
[DockerDeployment.md](DockerDeployment.md)). A rejected request gets `429` with `Retry-After: 1`, a `SecurityLog`
line, and an increment of `wikantik_ratelimit.rejected_total{tier=default|expensive|session}`.

Configure it with environment variables, read once at startup. A limit of `0` disables
that bucket and all zeros disable the filter:

| Variable | Default |
|---|---|
| `WIKANTIK_RATELIMIT_DEFAULT_PERCLIENT` | `25` |
| `WIKANTIK_RATELIMIT_EXPENSIVE_PERCLIENT` | `3` |
| `WIKANTIK_RATELIMIT_EXPENSIVE_GLOBAL` | `10` |
| `WIKANTIK_RATELIMIT_EXPENSIVE_PATHS` | `/api/bundle,/api/search,/sparql` |
| `WIKANTIK_RATELIMIT_SESSION_PERCLIENT` | `100` |
| `WIKANTIK_RATELIMIT_SESSION_PATHS` | `/api/collab/` (set but blank disables session paths; prefixes shallower than two segments are refused) |
| `WIKANTIK_RATELIMIT_EXEMPT_CIDRS` | empty |

**Get the proxy header right.** If the configured header does not match what your proxy
sends, every request appears to come from the proxy's own loopback or private address.
If the proxy is on loopback, loopback is exempt from rate limiting, so nobody is limited.
If the proxy is on a private but non-loopback address, every client shares one
rate-limit bucket. Either way, `InternalNetworkFilter` would let anyone
reach `/metrics` and `/api/health`, and any `mcp.access.allowedCidrs` or
`tools.access.allowedCidrs` entry covering that address would trust every caller. The
reverse is just as dangerous: a proxy that forwards a client-supplied copy of the
trusted header lets clients spoof `127.0.0.1`. Make the proxy overwrite the header, and
check the result after any proxy change.

### Public ontology surfaces

`/sparql`, `/id/{type}/{id}` and `/export/*` are public, read-only and permissive
about cross-origin access. They are safe to leave public because of a public/restricted
split: `PublicProjectionFilter` keeps pages (and the concepts hanging off them) that an anonymous guest
cannot view out of the materialised dataset entirely, so restricted content cannot be
queried. `/sparql` rejects update operations and caps results and run time. A page's
`dct:creator` comes from its `author:` frontmatter line: a value that is an account's login is
published as that account's display name, never as the login. See
[OntologyManagement.md](OntologyManagement.md).

## Reduce risk from risky features

### Work notification webhooks

Webhooks (`wikantik.work.notify.webhooks.enabled`, off by default) are an outbound path. Every address, and every redirect hop, passes the connector egress guard and must be https. The generic format carries an `X-Wikantik-Signature: sha256=<HMAC-SHA256 of the body>` header; the URL and secret are never returned after creation. Deliveries send only what the owning lead could see and pause when that person stops being a lead. Notification email carries the item key, title and action only by default (`wikantik.work.notify.email.detail`); the inbox and email re-check the reader's standing each time.

### Work attachments

Files attached to work items (`wikantik.work.enabled`) are served from the item's own route, `/api/work/items/{key}/attachments/{id}`, and are as visible as the item: a caller who cannot see the item, or asks for another item's attachment id, gets the same 404. The stored type is decided from the file's bytes, never from the name or the uploader's claim. Only PNG, JPEG, GIF and WebP are shown inline (`Cache-Control: private, max-age=300`); every other type, including HTML and SVG, is sent as `application/octet-stream` with `Content-Disposition: attachment` and `Cache-Control: private, no-store`. Every download carries `X-Content-Type-Options: nosniff` and a `Content-Security-Policy: sandbox; default-src 'none'` header in addition to the site policy. The file name is cleaned on upload and encoded in the header (RFC 5987), so it cannot break out of it. A page can never make the renderer look an attachment up: the `work-attachment:<id>` token in item text is rewritten to its own item's download route only. Viewers may not upload; a member or agent may upload and remove their own, a lead or administrator may remove any. A download is streamed in 256 KiB pieces, so a large file does not sit in heap. A reporter's own uploads to one item are capped (`wikantik.work.attachments.reporterItemBytes`, 10 MiB; files they removed still count; 413 `reporter_full`). Per-file and per-item limits are in [WikantikOperations](WikantikOperations.md) section 1.18.

### Work code-host hook

`POST /api/work/hooks/{product}/{github|generic}` (`wikantik.work.codehost.enabled`, off by default; only reachable with `wikantik.work.enabled`) is the one `/api/work/*` route with **no session, no API key and no Origin**: a code host calls it. Its only credential is an HMAC-SHA256 of the exact body bytes with the product's hook secret (`X-Hub-Signature-256` or `X-Wikantik-Signature`), compared in constant time after exactly one HMAC is computed whether or not the hook exists. Every refusal before the size check and every signature failure (unknown or archived product, no hook, disabled hook, missing or wrong signature, wrong algorithm prefix, any method but POST) is **one identical 404**, so the route does not say which products exist or have a hook. The signature header's shape is checked before the body is read: a missing or malformed one is the same 404, the body is never read and no product is looked up; an unknown product does the same reads and one HMAC as a wrong signature. Refusals before verification are logged at DEBUG only (nothing raw is echoed) and counted by reason in `wikantik_work_codehost_rejected_total{reason}`. A body over `wikantik.work.codehost.maxBodyBytes` (default 1 MiB), declared or read, is 413 before the signature is checked, and is the only answer that shows the endpoint is switched on. It needs no CSRF exemption: `/api/*` is Origin-checked, a code host sends no Origin and the route acts on no cookie; a browser with a foreign Origin is refused. The secret (256 bits, shown once, never logged or returned again, rotated by turning the hook on again) belongs to one product, and a delivery can only fill in the change records of items that target that product. It never moves an item, and a delivery writes as the system actor, which has no standing and is refused by every other writer. Abuse is limited by the per-IP rate limit on `/api/*`; a replayed delivery is idempotent. **Attribution:** a push is attributed to the pusher the host asserts (`sender.login`), never to a commit's author or address, so a forged commit address cannot make a push appear to be someone else's. **Known limit (rate limit):** the limit is keyed on the address Tomcat's `RemoteIpValve` derives from the proxy's client-IP header, and `docker/config/server.xml` leaves `internalProxies` at Tomcat's default, which trusts any private-range peer. A host on the LAN or a docker network can set that header to any value, and `127.0.0.1` is exempt from `RateLimitFilter` entirely; the limit holds only for callers arriving through the trusted proxy, which must overwrite a client-supplied `CF-Connecting-IP` / `X-Forwarded-For`. Restricting `internalProxies` to the proxy is an open follow-up. **Known limit (identity):** the identity mapping relies on two trust roots outside the wiki: GitHub setting a commit's `author.username` only for an address verified on that account, and a wiki profile e-mail belonging to its user. Every commit author in a push can teach a mapping (first mapping wins), so a user whose profile names someone else's GitHub address, unused by any other wiki account, would have that person's later code-host activity attributed to them. A merge flagged outside policy tells the project's leads in their inbox (and email); that notice is shown, counted and mailed only while the flag still waits, so a flag a later delivery clears or supersedes, or that any lead acknowledges, disappears for every lead. The hook has not yet received real GitHub traffic, only signed fixtures, and GitHub does not resend a failed delivery by itself. Operator notes: [WikantikOperations](WikantikOperations.md) section 1.19.

### Work intake (reporters)

A project lead (or an administrator) can give a person or a group the `reporter` role. A reporter is not a member: they may file an item through `/work/submit` (`POST /api/work/intake/items`) and then read, comment on, attach files to and follow **only the items they filed**. Every other work route (the board, other items, an item's parent, links, changes and deployments, products, agents, find, sprints, flow figures, saved filters, webhooks) answers a reporter exactly as it answers a stranger, with the same 404 or empty list, and the reporter's own view is built from an explicit field list that holds no assignee, label, queue, estimate, parent, link or note. A reporter reads the whole discussion on their item, including members' comment text, mentioned display names and agent author names (there are no internal comments), and the body as members edit it; put anything internal elsewhere. Notices to a reporter carry only status changes and comments on their own items, with no note and no assignee. An agent can never hold the role, and a reporter's `work` API key reaches what their session reaches and nothing more.

**Filing is capped, comments are not.** A reporter-only caller may file `wikantik.work.intake.maxPerDay` items (default 20, `0` = no cap) in a rolling 24 hours across the whole wiki (humans only; members are not held to it); the next is 429 `intake_limit`. Count and insert run under a per-login advisory lock, so a parallel burst cannot pass the cap. Giving `reporter` to a broad group still lets that whole group comment without a limit; a lead stops abuse by removing the reporter row, which takes effect at once. Text is limited to 20,000 characters for a request and for a comment. **That is also a storage grant:** a reporter may file up to the daily cap and attach up to their own share (`wikantik.work.attachments.reporterItemBytes`, 10 MiB by default, removed files counted) to each item; there is no per-person or wiki-wide total, and the bytes live in the wiki database and so in every backup. A lead who gives `reporter` to a broad group opens that to the whole group; removing the reporter row stops it (removed files free their space only through autovacuum). **A reporter never receives a user id:** mention tokens in the item body and comments reach a reporter as display names, in the text and the rendered HTML alike (members see the stored text). A blank member principal is refused (V095 CHECK and a store guard), so no empty value can match every person. **Accepted limit:** item keys are per project but attachment, comment and event ids come from global sequences, so anyone who can see any of them can infer how much work the whole wiki has done; ids never grant access, since every read also names the item. The project key `SUBMIT` is reserved, and V091 refuses an agent role other than `viewer` or `member`; see [WikantikOperations](WikantikOperations.md#121-work-intake-and-the-reporter-role-checks-before-deploying).

### Connector egress guard

Connector HTTP fetches (web crawler, sitemap, feed, GitHub, Confluence) pass through
`EgressGuard`, a server-side-request-forgery control. It rejects any URL whose scheme
is not `http` or `https`, and any host that resolves to a loopback, private,
link-local (including the cloud metadata address `169.254.169.254`), multicast or
unspecified address, or an IPv6 unique-local address. It re-validates every redirect
hop, up to 5. To crawl an internal host on purpose, start the JVM with
`-Dwikantik.connectors.egress.allowPrivate=true`; the setting is read only as a system
property, and the scheme check still applies. The `filesystem` connector type is
properties-only and cannot be created from the admin UI. See
[Connectors.md](Connectors.md).

### JDBCPlugin

`JDBCPlugin` runs SQL authored in a page against the wiki's own datasource, using the
application's database role. It is off by default behind `wikantik.plugin.jdbc.enabled`
(`false`), checked before anything else. The additional admin check applies to the
user **viewing** the page, not to the author, so the real risk is an editor planting SQL
that runs, with the application's database role, when an administrator views the page.
Enable it only if you accept that a high-privilege database role executes
editor-supplied SQL.

### Render-cache isolation

A render that depends on the viewer (an ACL-aware include, a `$username` variable)
flags itself with `Context.VAR_VIEWER_SENSITIVE`. Those renders are excluded from the
principal-less document and HTML caches, so output rendered for one user is never
served to another.

### Other defaults

- Deserialization uses `ObjectInputFilter` allow-lists wherever an
  `ObjectInputStream` is used.
- Responses carry `Content-Security-Policy`, `Strict-Transport-Security`,
  `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`,
  `Referrer-Policy: no-referrer-when-downgrade`
  and `Cross-Origin-Resource-Policy: same-origin`, applied by the filters in `web.xml`
  (`CSPFilter`, `STSFilter`, `ClickJackFilter`, `ContentTypeOptionsFilter`,
  `ReferrerPolicyFilter`, `CORPFilter`). `Cross-Origin-Embedder-Policy` is deliberately
  not sent: `require-corp` would block the embedded YouTube player, and nothing in Wikantik
  needs cross-origin isolation. The CSP's `frame-src` allows only
  `https://www.youtube-nocookie.com`, for the `YouTube` plugin's click-to-play iframe.
- `/api/health` and `/metrics` are reachable only from loopback and RFC 1918 networks
  (`InternalNetworkFilter`).
- MCP write tools refuse system pages; `wikantik.systemPages.mcpEditable` (default
  `About`) lists the exact page names that stay editable.

## Where to go next

- [ApiKeys.md](ApiKeys.md), [McpAgents.md](McpAgents.md): keys, scopes and the tool catalogue.
- [SingleSignOn.md](SingleSignOn.md), [ScimProvisioning.md](ScimProvisioning.md): IdP integration.
- [AuditLog.md](AuditLog.md): review and verify the audit trail.
- [Connectors.md](Connectors.md), [OntologyManagement.md](OntologyManagement.md), [RetrievalQuality.md](RetrievalQuality.md): the subsystems whose security notes are summarised above.
- [Security policy](../../SECURITY.md): how to report a vulnerability.
