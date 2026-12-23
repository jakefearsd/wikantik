# Gemini Development Guide: Tactical Refactoring & Feature Additions

This guide orients Gemini to the Wikantik codebase for the primary purposes of **article writing**, **tactical quality refactoring** and **minor feature additions**. 

### 1. Authoritative Rules (Via CLAUDE.md)
*   **TDD First:** Always write or update a test before fixing a bug or refactoring.
*   **Direct to Main:** Work directly on `main`; no PRs or feature branches.
*   **No Silent Failures:** Never swallow exceptions. Use `LOG.warn()` with context.
*   **Token Efficiency:** Use targeted reads (`start_line`/`end_line`) and `grep_search` to minimize context waste.
*   **Verification:** A task is incomplete until `mvn compile` (module-specific) and relevant tests pass.

---

### 2. Article Authoring & Structural Spine
Writing content is a first-class engineering task in Wikantik. Every article must maintain the machine-readable "Structural Spine".

*   **Syntax Authority:** Refer to `docs/wikantik-pages/TextFormattingRules.md`. Use CommonMark with Flexmark extensions.
*   **Frontmatter is Mandatory (by convention, not by the engine):** Every page must start with a valid YAML block carrying `title`, `type`, `cluster`, `status`, `date`, and `summary`. Note what the server actually enforces: only *malformed YAML* is a hard 422 — `SchemaDrivenFrontmatterValidator` treats field-value problems as advisory **warnings** so corpus pages with non-kebab clusters or non-ISO dates still save. `FrontmatterSchema` declares no required fields. Treat the list above as the house standard you are expected to meet, not as something a failed save will catch for you.
*   **`cluster:` is scalar-or-list:** on a non-hub page it may name several clusters; the **first entry is primary** and drives breadcrumbs, JSON-LD `articleSection`, sidebar placement, and the embedding prefix. A `type: hub` page's `cluster:` must stay scalar — a list-valued hub is a save-time error. The hub page is what *declares* a cluster exists. The old `hubs:` field is gone.
*   **Canonical IDs:** The `canonical_id` (ULID) is stable for the life of the page and is the only authoritative linking mechanism. It is auto-injected by `StructuralSpinePageFilter` on first save. **Never modify or delete it.**
*   **Runbooks:** Pages of `type: runbook` must include a fully populated `runbook:` block (see `TextFormattingRules.md` for schema).
*   **Verification Metadata:** Use the `mark_page_verified` MCP tool to stamp `verified_at` and `verified_by`.
*   **No `kg_include`:** The Knowledge Graph was removed, so that field does nothing. Do not write it.

---

### 3. Tactical Refactoring Guidelines
When performing refactoring (e.g., decoupling `WikiEngine` or modernizing legacy JSPWiki code):

*   **No new service locator calls:** Do not add `WikiEngine#getManager` callers or `mgr_*` fields. Register late-bound services with `engine.setManager(Type.class, impl)` from the owning `*WiringHelper` ([ADR-0008](docs/adr/0008-late-bound-service-registration.md)); `DecompositionArchTest` enforces this.
*   **Interface Over Implementation:** Always code against the interfaces in `wikantik-api`, not the implementations in `wikantik-main`.
*   **Clean Up Legacy "Junk":** Replace legacy `TextUtil` or manual string manipulation with modern Java 25 features (`String.formatted()`, `Record` classes, or the `java.nio.file` API) where it improves readability.
*   **Maintain Semantic Stability:** Ensure that refactors do not break `canonical_id` stability or frontmatter parsing logic.

---

### 4. Minor Feature Addition Workflow
For adding small features like new Plugins, Filters, or REST endpoints:

*   **New Plugins:** Implement `com.wikantik.api.plugin.Plugin` and add the package to `wikantik.plugin.searchPath` in `wikantik-custom.properties`.
*   **New Filters:** Implement `com.wikantik.api.filters.PageFilter`. Note that `StructuralSpinePageFilter` and `RunbookValidationPageFilter` are critical—do not interfere with their priority levels.
*   **New MCP Tools:** Add to `com.wikantik.mcp.McpToolRegistry` (Admin) or `com.wikantik.knowledge.mcp` (Knowledge). Tool names MUST be `snake_case`. A new admin tool must also be listed in `wikantik-mcp-instructions.txt` and in `McpProtocolIT.EXPECTED_TOOLS`, or the drift tests fail.
*   **Small REST Endpoints:** Write a `@RestController` that extends `RestServletBase` to inherit ACL and policy grant enforcement, with its URLs in `@RequestMapping` on the class. Register it in `WikiControllers` (`wikantik-war`, package `com.wikantik.boot`; there is no `web.xml`) and in `wikantik-war/src/main/surface/container-surface.json`; filters go in `WikiFilters`, or in the chains of `SecurityConfig` when they check access or set security headers.

---

### 5. Build & Verification (Tactical Loop)
To keep the feedback loop fast and avoid massive context builds:

```bash
# 1. Compile only the affected module (e.g., wikantik-main)
mvn compile -pl wikantik-main -am -q

# 2. Run only the specific test affected
mvn test -pl wikantik-main -Dtest=MyNewFeatureTest

# 3. Note: Main is an ordinary page that only an Admin may write (wikantik.systemPages.adminEditOnly); it is not generated.

# 4. Final tactical deploy (first time: bin/deploy-local.sh)
mvn clean install -DskipTests -T 1C
bin/redeploy.sh
```

---

### 6. Gemini Performance Tips
*   **Ask for Context:** If a refactor involves a manager you haven't seen yet, ask me to grep for its usage in `WikiEngine` or `WikiContext` first.
*   **Reasoning Over Code:** I excel at identifying patterns (like the "Service Locator" anti-pattern). Ask for an architectural opinion before I start editing large files.
*   **Surgical Edits:** Favor the `replace` tool for targeted changes over `write_file` to keep the diffs clean and understandable.
