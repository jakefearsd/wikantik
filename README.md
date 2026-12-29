# Wikantik

[![License: Apache 2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Java 25](https://img.shields.io/badge/Java-25-orange.svg)](https://openjdk.org/projects/jdk/25/)
[![PostgreSQL 15+](https://img.shields.io/badge/PostgreSQL-15%2B-336791.svg?logo=postgresql&logoColor=white)](https://www.postgresql.org/)
[![Spring Boot 4.2](https://img.shields.io/badge/Spring%20Boot-4.2-6DB33F.svg?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Release](https://github.com/jakefearsd/wikantik/actions/workflows/release.yml/badge.svg)](https://github.com/jakefearsd/wikantik/actions/workflows/release.yml)
[![Last commit](https://img.shields.io/github/last-commit/jakefearsd/wikantik)](https://github.com/jakefearsd/wikantik/commits/main)
[![Code of Conduct](https://img.shields.io/badge/Code_of_Conduct-Contributor_Covenant_2.1-blueviolet)](CODE_OF_CONDUCT.md)

> A Markdown-native wiki for people and AI agents: hybrid retrieval (BM25 and
> dense vectors), two MCP servers, and a rich editor with diagrams. It is one
> Spring Boot application (embedded Tomcat) on PostgreSQL with pgvector.

**See it running:** [wiki.wikantik.com](https://wiki.wikantik.com/) is a live Wikantik instance, and
[www.wikantik.com](https://www.wikantik.com/) explains the product.

## What is Wikantik?

Wikantik is a Java wiki engine, rebuilt from Apache JSPWiki, that stores pages as Markdown with YAML frontmatter. A React single-page application is the web interface. For programs it offers a REST API, two Model Context Protocol (MCP) servers (one for administration, one for knowledge that never changes a page) and an OpenAPI tool server. It also serves health checks, Prometheus metrics and structured logs.

Pages are grouped into clusters, each declared by a hub page. Lucene indexes them for full-text search, and a hybrid BM25 plus dense-vector pipeline ranks the results.

## Why Wikantik?

- **Built for agents as well as readers.** An agent asks a question and gets a *context bundle*: ranked, de-duplicated sections with version-pinned citations. Wikantik never synthesizes an answer ([ADR-0001](docs/adr/0001-rag-returns-context-bundle-not-synthesized-answer.md)).
- **No chat model.** Wikantik calls an embedding model and nothing else. Set `wikantik.genai.mode=none` to run without even that ([CostTiers](docs/admin/CostTiers.md)).
- **Links are real.** The *Page Graph* is made only of the wikilinks that appear in page bodies. The LLM-extracted Knowledge Graph was removed in 2026-11.
- **One database.** PostgreSQL with pgvector holds users, policy, the audit log and the embeddings. Pages stay Markdown files on disk.
- **Self-hosted, Apache 2.0.** Run it on your own servers, or ask about the [managed option](https://www.wikantik.com/).

The table compares it with other wikis. The Wikantik column is checked against the code; the others are a summary and can be out of date.

| Capability | Wikantik | BookStack | Outline | Wiki.js | MediaWiki | Confluence | Notion |
|---|---|---|---|---|---|---|---|
| **License** | Apache 2.0 | MIT | BSL → Apache | AGPL | GPLv2 | Proprietary | Proprietary |
| **Self-host** | ✅ | ✅ | ✅ | ✅ | ✅ | Data Center only, end of life March 2029 | ❌ |
| **MCP server(s) for agents** | ✅ In your own server: an admin and a knowledge endpoint | ❌ | ❌ | ❌ | ❌ | Vendor-hosted | Vendor-hosted |
| **OpenAPI tool surface** | ✅ (`/tools/*`) | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ |
| **Hybrid retrieval (BM25 + dense)** | ✅ Lucene HNSW or pgvector, embeddings from Ollama | ❌ | ❌ | ❌ | ❌ | ✅ (recent) | ✅ |
| **Queryable RDF/SPARQL ontology** | ✅ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ |
| **Page Graph viewer** (real wikilinks) | ✅ Cytoscape, filterable | partial | ❌ | ❌ | ❌ | ❌ | ❌ |
| **Token-budgeted "for-agent" projection** | ✅ `/api/pages/for-agent/{id}` | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ |
| **Runbook page type + verification metadata** | ✅ | ❌ | ❌ | ❌ | ❌ | ❌ | partial |
| **Markdown-native (file-tree authoring)** | ✅ | partial | ✅ | ✅ | ❌ | ❌ | ❌ |
| **Stack** | Java 25 / Spring Boot (embedded Tomcat) / PostgreSQL + pgvector / React | PHP / Laravel | Node.js | Node.js | PHP | JVM | proprietary |
| **AGPL-style copyleft** | no (Apache 2.0) | no | no | **yes** | no (GPLv2) | n/a | n/a |

Wikantik may not fit if you need self-service sign-up to a hosted service ([CloudDeployment](docs/admin/CloudDeployment.md) provisions a VM on AWS or GCP, but you operate it), or real-time collaborative editing out of the box (it exists but is off until you set `wikantik.collab.enabled=true`: [CollaborativeEditing](docs/user/CollaborativeEditing.md)). Without an embedding model, search falls back to BM25 only.

## Try it

You need Git and Docker with the Compose plugin. The first build downloads Maven and npm dependencies, so allow several minutes and a network connection.

1. Clone the repository and copy the settings template:

   ```bash
   git clone https://github.com/jakefearsd/wikantik.git
   cd wikantik
   cp .env.example .env
   ```

2. Edit `.env` and replace `POSTGRES_PASSWORD=CHANGEME` with a password of your own. The database is created with it, so set it before the first start.
3. Build the image and start PostgreSQL and the wiki:

   ```bash
   bin/container.sh build
   bin/container.sh -e base up -d
   ```

4. Wait until the wiki answers (about a minute on first start, while it applies the database migrations):

   ```bash
   curl -fsS http://localhost:8080/api/health
   ```

5. Open <http://localhost:8080/> and sign in as `admin` with the password `admin123`. You must choose a new password before you can do anything else.

Search is keyword-only (BM25) at this point, because the image bundles no embedding model. To add dense retrieval, run an Ollama server that has pulled `qwen3-embedding:0.6b`, set `WIKANTIK_EMBEDDING_BASE_URL` in `.env` to its address, and run `bin/container.sh -e base restart`. To stay keyword-only on purpose, set `WIKANTIK_GENAI_MODE=none`.

Stop the stack with `bin/container.sh -e base down`; add `--volumes` to delete the database and pages as well. If port 8080 is taken, set `WIKANTIK_HOST_PORT=18080` in `.env`. [GettingStartedGuide](docs/admin/GettingStartedGuide.md) covers the first login in detail, the bare-metal path for development, and common pitfalls. A running instance to look at first: [wiki.wikantik.com](https://wiki.wikantik.com/), for example [WikantikPlatformHub](https://wiki.wikantik.com/wiki/WikantikPlatformHub), [GoodMcpDesign](https://wiki.wikantik.com/wiki/GoodMcpDesign) and [AgentCookbook](https://wiki.wikantik.com/wiki/AgentCookbook).

## Connect a coding agent

Any MCP client can read the wiki. These steps are for Claude Code; [McpAgents](docs/admin/McpAgents.md) has the details and the other clients.

1. **Create a key** at `/admin/apikeys`. Choose the scope by what the agent may see:

   | Scope | The agent can | Who can create the key |
   |---|---|---|
   | `mcp_read` | search and read public pages | any signed-in user, under Preferences |
   | `mcp_agent` | also read private clusters, such as host pages and runbooks | an administrator |
   | `mcp_admin` | also write pages, through the admin server; treat it as an administrator's password | an administrator |

2. **Put the key in your own environment** as `WIKANTIK_API_KEY`, never in a committed file, and add the server to the project's `.mcp.json`:

   ```json
   {
     "mcpServers": {
       "wikantik-knowledge": {
         "type": "http",
         "url": "https://wiki.example.com/knowledge-mcp",
         "headers": { "Authorization": "Bearer ${WIKANTIK_API_KEY}" }
       }
     }
   }
   ```

3. **Try it.** Ask the agent something only your wiki knows. It should call `assemble_bundle` and name the pages it used.
4. **Optional: a briefing at the start of every session.** A hook adds the project's pages and the shared pages they cite to the first prompt: [Claude Code](clients/claude-code/README.md), [Antigravity](clients/antigravity/README.md). The [wiki-context skill](clients/skills/wiki-context/SKILL.md) teaches an agent when to search, when to read a whole page and how to cite.

Each section an agent receives says when its page was last edited and verified. If a newer decision has replaced it, the section carries that note too ([RagContextBundle](docs/admin/RagContextBundle.md#change-notes-and-dates)).

## Deploy it

- **One Docker host.** [DockerDeployment](docs/admin/DockerDeployment.md) covers the production overlay (backup sidecar, bind-mounted pages, resource limits), environment variables, upgrades and the blue/green topology. Release images are published to `ghcr.io/jakefearsd/wikantik` as `X.Y.Z` and `latest`.
- **A cloud VM.** [CloudDeployment](docs/admin/CloudDeployment.md) runs the same Compose stack on AWS or GCP with reference Terraform modules.
- **Without Docker**, `Wikantik.war` and `bin/wikantik-run.sh` on JDK 25, against a PostgreSQL server you manage (your own Tomcat is not supported): [GettingStartedGuide](docs/admin/GettingStartedGuide.md) (Path B) and [PostgreSQL](docs/admin/PostgreSQL.md).

Before you expose a wiki to the internet, read [Security](docs/admin/Security.md), and set up [BackupAndRecovery](docs/admin/BackupAndRecovery.md). The operator handbook is [WikantikOperations](docs/admin/WikantikOperations.md).

## Read on

### Documentation

The full index is [docs/README.md](docs/README.md):

- **Users**: [reading, editing, linking and searching pages](docs/README.md#users)
- **Admins**: [install, configure, secure, integrate and operate](docs/README.md#admins)
- **Developers**: [building, testing, architecture and quality](docs/README.md#developers)
- **Archive**: [historical documents](docs/README.md#archive)

### What it can do

- **Markdown authoring** with frontmatter, wikilinks, embeds and LaTeX math: [Editing](docs/user/Editing.md), [Linking](docs/user/Linking.md), [Frontmatter](docs/user/Frontmatter.md), [MathematicalNotation](docs/user/MathematicalNotation.md)
- **Rich and Source editing modes** (Mod+E switches), grid table editing, a synchronised preview pane, and **paste as Markdown** from Google Docs, Word, Confluence, GitHub or any web page, with pasted images uploaded as attachments: [Editing](docs/user/Editing.md)
- **Diagrams in fenced blocks**: ` ```mermaid ` is drawn in the browser, ` ```plantuml ` is drawn on the server in PlantUML's sandbox profile, and both are validated against one shared rule set: [Editing](docs/user/Editing.md)
- **Collaborative editing**: one shared draft per page, live presence and cursors, publish with attribution (off by default, `wikantik.collab.enabled`): [CollaborativeEditing](docs/user/CollaborativeEditing.md)
- **Clusters declared by hub pages**, with multiple memberships per page: [ClustersAndHubs](docs/user/ClustersAndHubs.md)
- **Search**, quick switcher and command palette: [Search](docs/user/Search.md)
- **Reader comment threads and @-mentions**, with an opt-in loop where agents answer threads through the admin MCP (an agent may resolve a thread only when it holds a comment from a person who could edit the page), and version-pinned **citations** that flag stale quotes: [CommentsAndMentions](docs/user/CommentsAndMentions.md), [Citations](docs/user/Citations.md)
- **Obsidian dialect and vault import/export**: block references, `==highlights==`, `%%comments%%` hidden from readers who cannot edit, and inline `#tags`: [ObsidianImportExport](docs/user/ObsidianImportExport.md)
- **MCP servers and an OpenAPI tool server** for AI agents (admin and knowledge MCP, plus `/tools/*`); tool lists and counts are in [McpAgents](docs/admin/McpAgents.md)
- **RAG context bundle and session briefing** (`/api/bundle`, `/api/briefing`), with page dates and notes on replaced decisions: [RagContextBundle](docs/admin/RagContextBundle.md)
- **Raw content and change feed** for crawlers and RAG pipelines: [IndexingSupport](docs/admin/IndexingSupport.md)
- **External-source connectors** that sync into derived pages, plus document ingest: [Connectors](docs/admin/Connectors.md), [DerivedPagesAndIngest](docs/admin/DerivedPagesAndIngest.md)
- **RDF/OWL ontology** with public SPARQL: [OntologyManagement](docs/admin/OntologyManagement.md)
- **Embedding spend switch** (`wikantik.genai.mode=full|none`): [CostTiers](docs/admin/CostTiers.md)
- **Search that holds under load**: query-embedding concurrency is learned from the embedder, and a search over the limit, or with the embedder down, falls back to BM25 at once: [WikantikOperations](docs/admin/WikantikOperations.md#114-search-under-load-query-embedding-concurrency)
- **Authentication and authorization**: database-backed policy grants and groups, private clusters hidden from everyone but admins, named groups and your own coding agents' keys, SSO, SCIM, scoped API keys, and a tamper-evident audit log: [Security](docs/admin/Security.md), [SingleSignOn](docs/admin/SingleSignOn.md), [ScimProvisioning](docs/admin/ScimProvisioning.md), [ApiKeys](docs/admin/ApiKeys.md), [AuditLog](docs/admin/AuditLog.md)
- **Admin panel** at `/admin/`: [AdminPanel](docs/admin/AdminPanel.md)
- **SEO controls**: sitemap dates from real content changes, noindexed clusters (`wikantik.seo.noindexClusters`) and 410 Gone for retired pages (`wikantik.seo.gonePages`): [SeoAndCrawling](docs/admin/SeoAndCrawling.md)
- **Operations**: health, metrics, backups, retrieval-quality and drift dashboards: [WikantikOperations](docs/admin/WikantikOperations.md)

### Architecture at a glance

```mermaid
flowchart LR
    subgraph clients [Clients]
        Browser["Web browser<br/>(React SPA)"]
        Agent["LLM agents"]
        Crawler["Crawlers / RAG pipelines"]
        IdP["Identity provider"]
    end

    subgraph app [Wikantik application]
        SPA["/<br/>React SPA shell"]
        REST["/api/*<br/>REST API"]
        Admin["/admin/*<br/>Admin REST"]
        Raw["/wiki/{slug}?format=md|json<br/>Raw content"]
        Changes["/api/changes<br/>Change feed"]
        Bundle["/api/bundle, /api/briefing<br/>Context bundle + briefing"]
        AdminMCP["/wikantik-admin-mcp<br/>Admin MCP"]
        KnowMCP["/knowledge-mcp<br/>Knowledge MCP"]
        Tools["/tools/*<br/>OpenAPI tool server"]
        RDF["/sparql, /id/*, /export/*<br/>Public RDF"]
        Scim["/scim/v2/*<br/>SCIM 2.0"]
        Health["/api/health, /metrics"]
    end

    subgraph data [Persistence]
        PG[("PostgreSQL + pgvector")]
        Pages[("Page tree<br/>Markdown + frontmatter")]
        Lucene[("Lucene index")]
    end

    Ollama["Ollama<br/>embeddings"]

    Browser --> SPA
    Browser --> REST
    Browser --> Admin
    Crawler --> Raw
    Crawler --> Changes
    Crawler --> RDF
    Agent --> AdminMCP
    Agent --> KnowMCP
    Agent --> Tools
    Agent --> Bundle
    IdP --> Scim

    REST --> PG
    REST --> Pages
    REST --> Lucene
    Admin --> PG
    AdminMCP --> PG
    AdminMCP --> Pages
    KnowMCP --> PG
    KnowMCP --> Lucene
    Bundle --> PG
    Bundle --> Lucene
    RDF --> PG
    Raw --> Pages
    Changes --> Pages
    Tools --> Pages
    Tools --> Lucene
    Scim --> PG

    REST --> Ollama
    AdminMCP --> Ollama
```

The module map and counts are in [Architecture](docs/developer/Architecture.md).

## Project

- [Roadmap](ROADMAP.md) and [Changelog](CHANGELOG.md)
- [Contributing](CONTRIBUTING.md) and [Code of Conduct](CODE_OF_CONDUCT.md)
- [Security policy](SECURITY.md) and the operator guide [Security](docs/admin/Security.md)
- Licensed under the Apache License 2.0: [LICENSE](LICENSE), [NOTICE](NOTICE)
- Questions and bug reports: [GitHub Issues](https://github.com/jakefearsd/wikantik/issues)
