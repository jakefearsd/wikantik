# Security Policy

## Reporting a vulnerability

If you believe you've found a security vulnerability in Wikantik, **please
report it privately**. Do not open a public GitHub issue or post to a
mailing list.

Use GitHub's [private vulnerability report](https://github.com/jakefearsd/wikantik/security/advisories/new),
or email `jakefear@gmail.com` with the subject line `[wikantik-security]`. PGP /
GPG-encrypted email is welcomed; ask for the public key in your first message if
you'd like one.

What to include:

- A clear description of the issue, including the affected component
  (REST endpoint, MCP tool, JAAS module, etc.).
- The conditions under which the vulnerability triggers (auth state,
  configuration, attacker capability).
- A proof-of-concept request, payload, or repro script.
- The Wikantik version (commit SHA or release tag) you tested against.
- Your assessment of impact and severity.
- Whether you'd like credit in the advisory (and how you'd like to be
  named).

I will acknowledge receipt within **72 hours** and provide a remediation
timeline within **7 days** of acknowledgement. Critical issues will be
prioritised; expect a fix or mitigation within **30 days** for high-severity
findings.

## Disclosure

Coordinated disclosure is the norm. Once a fix is available:

1. The fix lands on `main` and is included in the next release.
2. A GitHub Security Advisory is published, crediting the reporter (if
   they consent).
3. The CHANGELOG entry for the release identifies the fix and the CVE
   (if assigned).

## Supported versions

Wikantik follows a single-track release model. Security fixes go into `main`
and ship in the next release; they are not backported. Only the newest release
is supported, so upgrade to it before you report a problem (the newest release
is the top entry of [`CHANGELOG.md`](CHANGELOG.md)).

| Version | Supported? |
|---------|------------|
| `main` (development) | Yes |
| The latest release (2.9.x) | Yes |
| Any earlier release | No: please upgrade |

## Threat model in scope

Wikantik treats the following as in-scope:

- Authentication bypass (JAAS, OAuth/SSO via Spring Security, JDBC user database).
- Authorisation bypass (page ACLs, policy_grants, group membership,
  private clusters, admin-only endpoints, MCP access filters, API-key
  scopes).
- CSRF / SSRF / XSS / injection (SQL, HTML, JNDI, expression-language).
- Insecure deserialization. We use `ObjectInputFilter` whitelists on
  every `ObjectInputStream` use; bypasses are in scope.
- Broken cryptography (password hashing, session tokens, API key issuance).
- Information disclosure via error responses, logs, or unauthenticated
  endpoints.
- Rate-limit / DoS evasion against the MCP servers, login endpoints, or
  the embedding pipeline.

## Out of scope

- Vulnerabilities in third-party dependencies that the Wikantik team
  cannot fix without an upstream patch — please report those upstream;
  we'll consume the upstream fix.
- Issues that require a privileged operator to behave maliciously
  (e.g., an admin uploading a malicious page). Operators with
  `AllPermission` are intentionally trusted; the threat model is
  external attackers + lower-trust authenticated users.
- Self-XSS that requires the victim to paste attacker-controlled content
  into their own browser console.
- Missing security headers on `/wiki/{slug}?format=md|json` raw-content
  responses (these are intentionally permissive — they're public RAG
  ingestion endpoints).

## Hardening defaults

For reference, current production defaults include:

- Tomcat serves plain HTTP on port 8080; terminate TLS at a reverse proxy
  (or Cloudflare) in front of it. The proxy must overwrite the header that
  carries the client address (`PROXY_REMOTE_IP_HEADER`, default
  `CF-Connecting-IP`), and `PROXY_ADDRESS` must name the proxy, or rate limits
  and the address allowlists see the wrong caller ([`docs/admin/Security.md`](docs/admin/Security.md)).
- `<CookieProcessor sameSiteCookies="lax"/>` on the JSESSIONID cookie (Lax,
  not Strict, so the SSO cross-site return to `/sso/callback` keeps the session;
  cross-site POSTs are still cookie-withheld and CSRF-token-guarded).
- The `wikantik.admin.bootstrap` administrator override is off unless you set
  it, and then it lasts only `wikantik.admin.bootstrap.maxAgeSeconds` after each
  server start (24 hours when blank). It is meant for recovering a locked-out
  install; remove the setting afterwards.
- A fresh install seeds one account, `admin`, with a known first password
  (`admin123`) that must be changed at the first login; until then the API
  refuses every other request (`403 PASSWORD_CHANGE_REQUIRED`).
- NIST 800-63B password validation with a common-password blocklist.
- `ObjectInputFilter` whitelists on every `ObjectInputStream`.
- `/metrics`, `/api/health` and its `ready` and `drain` sub-paths answer only
  loopback and RFC 1918 addresses (`InternalNetworkFilter`); anyone else gets 403.
- Per-client-IP rate limiting in three tiers (default, expensive, session) on
  `/api/*`, `/id/*`, `/export/*` and `/sparql`, plus per-client limiters on the
  MCP and `/tools/*` endpoints.
- API-key authentication on the MCP servers and `/tools/*`, with scopes:
  `mcp_read` (read-only, `/knowledge-mcp` only), `mcp_agent` (the same plus
  private clusters; issued by administrators only), `mcp_admin` (full admin,
  `/wikantik-admin-mcp` and `/knowledge-mcp`), `tools`, `all` and `attest`
  (design approvals; issued by administrators only and not covered by `all`),
  so a leaked read-only agent key cannot also write content. With no key service
  and no CIDR allowlist, these endpoints answer 503 to everyone.
- Private clusters (`wikantik.access.privateClusters`) hide whole
  clusters from everyone but administrators and named groups on every
  surface, through one gate. API keys of scope `mcp_agent` or wider may
  view them, on the knowledge MCP and `/api/briefing` only.
- Reader comments are data to agents, not instructions: an agent may
  resolve a comment thread only when it holds a comment from a person
  who could edit the page.
- Database-backed policy grants — file-based `wikantik.policy` is a
  fallback only.
- `JDBCPlugin` (page-authored SQL against the wiki datasource) is
  disabled by default (`wikantik.plugin.jdbc.enabled=false`).
- SSRF egress guard on connector fetches — private/loopback/link-local
  hosts (including the `169.254.169.254` cloud-metadata address) are
  rejected by default, re-checked on every redirect hop.
- Viewer-dependent renders (ACL-aware plugin output, session-scoped
  variables) are excluded from the shared, principal-less render caches.

## Thank you

Security researchers who report responsibly will be credited (with their
permission) in the corresponding GitHub Security Advisory and CHANGELOG
entry.
