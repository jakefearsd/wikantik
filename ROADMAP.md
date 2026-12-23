# Roadmap

This document captures the direction Wikantik is heading. It's not a
contract — priorities shift as the project gets used, and the canonical
record of what shipped is [`CHANGELOG.md`](CHANGELOG.md). For why a
specific past decision was made, see the design specs under
[`docs/superpowers/specs/`](docs/superpowers/specs/). A historical
strengths-and-weaknesses self-review is kept at
[`docs/archive/ArchitectureCritique.md`](docs/archive/ArchitectureCritique.md);
it is not a description of current behaviour.

## Shipped (2.x, live in production)

Wikantik runs in production at [wiki.wikantik.com](https://wiki.wikantik.com/) as a
container image published to `ghcr.io/jakefearsd/wikantik`. Work arrives as
incremental 2.x releases. [`CHANGELOG.md`](CHANGELOG.md) is the full record; the
highlights since 2.0:

- **Enterprise hardening.** SSO (OIDC and SAML via Spring Security), SCIM 2.0
  provisioning, the tamper-evident hash-chained audit log, off-box backups, a
  three-tier per-IP rate limiter, and split `mcp_read` / `mcp_admin` API-key
  scopes (2.4.18). The 2.4.12-2.4.18 wave added an SSRF egress guard on
  connector fetches, `JDBCPlugin` disabled by default, and viewer-dependent
  renders kept out of the shared render caches.
- **RAG-as-a-Service.** The wiki assembles a ranked, de-duplicated,
  version-pinned-cited *context bundle* rather than synthesizing an answer
  ([ADR-0001](docs/adr/0001-rag-returns-context-bundle-not-synthesized-answer.md)),
  plus budgeted session briefings for coding agents and first-class `cite://`
  citation edges with stale-citation self-healing. In 2.9.17-2.9.19 the knowledge
  MCP tools gained coverage-gated bundles, cluster scoping and a recalibrated
  `partial` threshold.
- **External-source connectors.** Seven connector types sync into derived
  pages, with database-backed configs, an encrypted credential store and a
  guided admin wizard.
- **The `wikantik:` RDF/OWL ontology.** A write-time SHACL gate and a public
  SPARQL, JSON-LD and dump surface behind a public-versus-restricted ACL split.
- **Cluster declaration** (2.4.0). The hub page is the authoritative
  declaration of its cluster, with scalar-or-list multi-membership and bulk
  `rename_cluster`
  ([ADR-0009](docs/adr/0009-cluster-taxonomy-is-frontmatter-projection-not-filesystem-hierarchy.md)).
- **Cloud reference deployments.** Single-VM Terraform modules for AWS and GCP,
  and a `wikantik.genai.mode` switch (`full` or `none`) for embedding spend.
  Wikantik calls an embedding model only; the LLM-extracted Knowledge Graph,
  the LLM reranker and query decomposition were removed in 2.5.13-2.5.15 after
  measurement.
- **Authoring** (2.5.x-2.9.x). Mermaid and sandboxed server-side PlantUML
  diagrams, paste as Markdown, the Obsidian dialect (block references,
  highlights, hidden comments, inline tags), Rich and Source editor modes with
  grid tables, collaborative editing with shared drafts and presence (off by
  default), live values such as `{{wiki:articles}}` (2.8.4), and the `YouTube`
  plugin (2.8.15).
- **The agent comment loop** (2.5.20). Readers anchor comments to passages and
  can let agents answer; the admin MCP lists and answers threads under a trust
  rule. Agents can also upload attachments (2.8.13) and file field reports
  about their own work (2.8.9).
- **Access and search operations.** Private clusters (2.5.16), noindexed
  clusters and 410 Gone for retired pages (2.8.3), adaptive query-embedding
  concurrency that sheds to BM25 instead of queueing (2.7.6-2.7.8), and the
  2.9.21 performance work (a memory-mapped dense index and bounded lexical
  reads).
- **Operations.** Reader analytics through a same-origin Umami proxy, off by
  default (2.8.5). Lease-mode high availability and the opt-in blue/green
  topology with `bin/bluegreen.sh` (2.8.17-2.9.0). Expand-then-contract
  migration rules with a deploy-time schema check (2.8.14). PostgreSQL 19 in
  the container stack (2.9.12). A generated HTTP API reference page
  (2.9.17).

## Next

These are intentions, not commitments.

- **Demo deployment.** [wiki.wikantik.com](https://wiki.wikantik.com/) is the
  public instance the README links to, and it carries the project's own design
  pages under [WikantikPlatformHub](https://wiki.wikantik.com/wiki/WikantikPlatformHub).
  Still open: a place where evaluators can try editing and the agent endpoints
  without an account on the production wiki.
- **MCP write surface.** Attachment-aware page diff and structured rollbacks.
  (Attachment upload, rename and delete already exist as admin MCP tools.)
- **Retrieval tuning loop.** The nightly retrieval-quality run and the
  optional bundle-eval run record metrics and flag a regression, but no build
  is gated on them. Make them a gate once enough history exists.
- **Turn on cluster-declaration enforcement.** The duplicate-declaration
  save-time 422 shipped dark:
  `wikantik.cluster_declaration.enforcement.enabled` defaults to `false`.
  Enable it only after `/admin/drift` shows a corpus free of duplicate
  declarations, because with duplicates present the offending hub pages become
  un-saveable.
- **Monitoring views.** The container exposes `/metrics` and JSON logs, but
  dashboards and alerts belong to the external monitoring stack (Grafana Alloy,
  Prometheus, Loki, Grafana) rather than this repository. The open work is a
  set of curated operator views there (ingest rate, retrieval latency,
  embedding queue depth).
- **Audit log egress.** The tamper-evident audit log lives only in the
  database, and `GET /admin/audit/export` returns the newest 1000 entries as
  CSV. A streaming exporter (syslog/CEF or an outbound webhook) would let
  organisations send records to a SIEM; the in-database hash chain would stay
  the source of truth.

## Later

- **Multi-tenant deployment.** A single Wikantik instance hosting
  multiple isolated wikis with shared MCP infrastructure.
- **Plugin marketplace.** Today Wikantik supports plugins but discovery
  is manual; eventually a curated registry.

## Considering / undecided

These are open questions. If you have an opinion, please weigh in via
an issue.

**Settled: license direction.** Wikantik stays Apache 2.0 — permissive
licensing (fork/embed/relicense derivatives without copyleft) is a
deliberate part of its market position (see the license comparison in
[README.md](README.md#why-wikantik)), not an open question. This is no
longer on the "undecided" list; a past revisiting of AGPL did not lead
to a change.

- **Hosted offering.** A paid hosted Wikantik (`wiki.example.com`-style
  multi-tenant SaaS) would fund development; no decision yet on
  whether to ship it.
- **Sponsorship.** GitHub Sponsors is configurable in
  [`.github/FUNDING.yml`](.github/FUNDING.yml) but disabled until a
  funding strategy is settled.

## Out of scope

- A heavyweight CMS feel (page templates, drag-drop layout builders).
  Wikantik is a knowledge base, not a website builder.
- A general-purpose vector database. PostgreSQL + pgvector is the
  one-and-only data store; that's a feature, not a limitation.
- Offline reading or editing. The web application needs a connection to the
  server.
- Rebuilding the JSP UI. The React SPA is the front end; the JSP-era
  rendering layer was retired during the rebrand.
