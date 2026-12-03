# YouTube Plugin Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `[{YouTube id='…' title='…'}]()` shows a click-to-play YouTube video in a page, degrades to a titled link without JavaScript, and is discoverable by editors, agents and search engines.

**Architecture:** A server plugin writes a sanitizer-safe `<figure class="wk-youtube">` (thumbnail link + caption link). The reader page adds a play button and swaps in a `youtube-nocookie.com` iframe on click. Headers allow that one frame source. Editor, MCP instructions, skill, docs and JSON-LD make the plugin and its videos findable.

**Tech Stack:** Java 25 (wikantik-main, wikantik-http, wikantik-war), React 19 + Vitest (wikantik-frontend).

**Spec:** `docs/superpowers/specs/2026-12-03-youtube-plugin-design.md`

## Global Constraints

- Plugin name is exactly `YouTube` (class `com.wikantik.plugin.YouTube`; the default search path finds it, no registration).
- Video id: exactly 11 characters of `[A-Za-z0-9_-]`. Params: `id` or `url` (one required), `title` (required), `start` (whole seconds ≥ 0, optional), `uploaded` (`YYYY-MM-DD`, optional). Single-quoted values.
- Watch link: `https://www.youtube.com/watch?v=ID`, plus `&t=Ns` when start > 0. Thumbnail: `https://i.ytimg.com/vi/ID/hqdefault.jpg`, `width="480" height="360"`. Player: `https://www.youtube-nocookie.com/embed/ID?autoplay=1&rel=0` plus `&start=N` when start > 0.
- Server HTML uses only elements/attributes `WikantikHtmlSanitizer` already allows: `figure.wk-youtube`, `a.wk-youtube-link` (`href`, `title`), `img` (`src`, `alt`, `width`, `height`), `figcaption`. Do not widen the sanitizer.
- No new `wikantik.*` configuration key.
- TDD: each behavior gets a test that fails first. Never swallow exceptions.
- Commits: stage files by name, 1–3 line messages, end with the two trailer lines the controller gives you. Never `git add -A`, never `git stash`.

## Review Focus

1. A title containing `'`, `"`, `<`, `&` or a `{$var}` — must be escaped everywhere it lands (alt, title attr, link text, iframe title, JSON-LD), never break out of an attribute.
2. A `url` with extra query parameters, a playlist parameter, a timestamp, `m.youtube.com`, or a non-YouTube host that merely contains "youtube" (`youtube.com.evil.example`) — the last must be refused.
3. Ctrl/Cmd/Shift/middle click on the thumbnail, and any click on the caption link — must behave as a normal link (open YouTube), not play inline.
4. A page re-render (edit, navigation back to the page, stale refresh) — the hydrate pass must be idempotent and an already-playing iframe must not be duplicated.
5. Two videos on one page — each plays its own id; JSON-LD lists both.

---

### Task 1: Server plugin `YouTube`

**Files:**
- Create: `wikantik-main/src/main/java/com/wikantik/plugin/YouTube.java`
- Create: `wikantik-main/src/main/java/com/wikantik/plugin/YouTubeVideo.java` (value + parsing, reused by Task 5)
- Test: `wikantik-main/src/test/java/com/wikantik/plugin/YouTubeVideoTest.java`, `wikantik-main/src/test/java/com/wikantik/plugin/YouTubeTest.java`

**Interfaces:**
- Produces: `public record YouTubeVideo( String id, String title, int start, java.time.LocalDate uploaded )` with
  `static YouTubeVideo fromParams( Map<String,String> params ) throws IllegalArgumentException` (message names the bad param),
  `static Optional<String> idFromUrl( String url )`, `String watchUrl()`, `String thumbnailUrl()`, `String embedUrl()` (`https://www.youtube.com/embed/ID`, for JSON-LD).
  `uploaded` is `null` when absent.
- `YouTube implements Plugin`: `execute` maps `IllegalArgumentException` to `PluginException` with the same message.

- [ ] **Step 1: Tests for `YouTubeVideo`** — `idFromUrl` accepts each of: `https://www.youtube.com/watch?v=dQw4w9WgXcQ`, `http://youtube.com/watch?feature=share&v=dQw4w9WgXcQ&t=42`, `https://m.youtube.com/watch?v=dQw4w9WgXcQ`, `https://youtu.be/dQw4w9WgXcQ?si=x`, `https://www.youtube.com/shorts/dQw4w9WgXcQ`, `https://www.youtube.com/embed/dQw4w9WgXcQ`, `https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ` → `dQw4w9WgXcQ`; returns empty for `https://youtube.com.evil.example/watch?v=dQw4w9WgXcQ`, `https://vimeo.com/123`, `javascript:alert(1)`, `https://www.youtube.com/watch?v=short`, `https://www.youtube.com/playlist?list=PL123`. `fromParams` refuses: neither id nor url, bad id, url that is not YouTube, missing/blank title, `start='-1'`, `start='1m'`, `uploaded='2026-13-01'`; accepts id with start `90` and uploaded `2026-11-30`. `watchUrl()` has `&t=90s` only when start > 0; `thumbnailUrl()` and `embedUrl()` as in Global Constraints. If both `id` and `url` are given they must agree, else refuse.
- [ ] **Step 2: Run, see them fail** — `mvn test -pl wikantik-main -Dtest='YouTube*Test'` (install upstream first if the SNAPSHOT is missing: `mvn install -pl wikantik-main -am -DskipTests -T 1C -q`).
- [ ] **Step 3: Implement `YouTubeVideo`** — parse with `java.net.URI`; host must equal (case-insensitive) one of `youtube.com`, `www.youtube.com`, `m.youtube.com`, `youtu.be`, `www.youtube-nocookie.com`, `youtube-nocookie.com`; scheme http or https.
- [ ] **Step 4: Tests for `YouTube` plugin** — with `TestEngine` (model: `ImageCITest`): output for `id='dQw4w9WgXcQ' title='Intro' start='90'` contains the figure, link, img and caption exactly as the spec's HTML (attributes entity-escaped via `TextUtil.replaceEntities`); a title `a"b<c>&'d` appears only escaped; missing title → `PluginException`. One test renders a whole page containing `[{YouTube id='dQw4w9WgXcQ' title='Intro'}]()` through the engine's normal HTML rendering (allowHTML on, so `WikantikHtmlSanitizer` runs) and asserts the figure, both links, the img `src` and the class names survive.
- [ ] **Step 5: Implement `YouTube.execute`**, run tests to green, commit (`feat(plugin): YouTube plugin writes a titled thumbnail link`).

### Task 2: Allow the YouTube player frame

**Files:**
- Modify: `wikantik-war/src/main/webapp/WEB-INF/web.xml` (remove the `COEPFilter` `<filter>` + `<filter-mapping>`, lines ~270-278; add `frame-src https://www.youtube-nocookie.com;` to `CSPValue`, line ~363; fix the nearby comment)
- Modify: `wikantik-war/src/test/java/com/wikantik/war/SecurityHeaderRegistrationTest.java` (lines ~188-196 list `COEPFilter` as required)
- Modify: `wikantik-it-tests/wikantik-it-test-rest/src/test/java/com/wikantik/its/rest/SecurityHeadersIT.java`
- Modify: `docs/admin/Security.md` (~585-588), `marketing/enterprise/security-hardening.html` (~148)

- [ ] **Step 1: Failing tests** — `SecurityHeaderRegistrationTest`: COEPFilter is NOT mapped (assert with a reason naming the YouTube player), CSP contains `frame-src https://www.youtube-nocookie.com` and still `default-src 'self'`, `frame-ancestors 'none'`, `object-src 'none'`. `SecurityHeadersIT`: a page response has no `Cross-Origin-Embedder-Policy` header and its CSP contains that `frame-src`.
- [ ] **Step 2: Run unit test, see it fail**: `mvn test -pl wikantik-war -Dtest=SecurityHeaderRegistrationTest`.
- [ ] **Step 3: Edit web.xml**; leave `COEPFilter.java` and its tests alone. Update the docs: say COEP is not sent because it would block the embedded YouTube player and nothing needs cross-origin isolation.
- [ ] **Step 4: Unit test green; run the IT**: `bin/run-tests.sh --module rest` (or note that the controller's gate runs it). Commit (`fix(http): allow the youtube-nocookie player frame; stop sending COEP`).

### Task 3: Click to play in the reader

**Files:**
- Create: `wikantik-frontend/src/utils/youtube.js` (`hydrateYouTube(root)`, `playYouTube(figure)`, `parseYouTubeLink(href) → {id, start} | null`)
- Create: `wikantik-frontend/src/utils/youtube.test.js`
- Modify: `wikantik-frontend/src/components/PageView.jsx` (new effect after `renderFences`, ~247-257; a branch in `handleContentClick`, ~540-600, BEFORE the anchor/outbound logic)
- Modify: the stylesheet that holds `.article-prose` rules (find it) for `.wk-youtube` (16:9 box, centered play button, focus ring using existing CSS tokens)

**Interfaces:**
- `hydrateYouTube(root)`: for each `figure.wk-youtube:not([data-yt-ready])` whose `a.wk-youtube-link` href parses, append `<button type="button" class="wk-youtube-play" aria-label="Play video: TITLE">` inside the link's parent figure (positioned over the thumbnail) and set `data-yt-ready`. Idempotent.
- `playYouTube(figure)`: replaces the `a.wk-youtube-link` with `div.wk-youtube-frame > iframe` (src per Global Constraints, `title`=img alt, `referrerpolicy="strict-origin-when-cross-origin"`, `allow="autoplay; encrypted-media; picture-in-picture; fullscreen"`, `allowfullscreen`), removes the button, sets `data-yt-playing`. A second call does nothing.

- [ ] **Step 1: Failing Vitest tests** (jsdom; build the server HTML from the spec): parse of watch links with/without `t=`; hydrate adds exactly one button and is idempotent; play builds the exact iframe src (`…?autoplay=1&rel=0&start=90`) and attributes; title with `"` and `<` lands as an attribute value, not markup; second play is a no-op; a figure whose href is not YouTube is left alone.
- [ ] **Step 2: Implement `youtube.js`**; green.
- [ ] **Step 3: PageView wiring** — effect `[page]` calling `hydrateYouTube(articleRef.current)`; in `handleContentClick`: if the target is inside `figure.wk-youtube` and is the `.wk-youtube-play` button or inside `a.wk-youtube-link`, and it is a plain primary click (`button === 0`, no ctrl/meta/shift/alt), `preventDefault()`, `playYouTube(figure)`, `track('video-play', …)` with the existing analytics helper's signature, and return. Caption links and modified clicks fall through to the existing logic. Add a PageView test for the plain click (iframe appears, no navigation, no `outbound-click`) and the ctrl-click (no iframe).
- [ ] **Step 4: CSS, eslint, `npx vitest run` green; commit** (`feat(frontend): YouTube thumbnails play in place`).

### Task 4: Editors can insert a video

**Files:**
- Create: `wikantik-frontend/src/components/editor/YouTubeForm.jsx` + `YouTubeForm.test.jsx` (mirror `AccessRuleForm.jsx`: `Modal`, `{open, onClose, onInsert}`)
- Modify: `wikantik-frontend/src/utils/editorCommands.js` (command `insert-video`, title "Insert video", slash, keywords `youtube`, `video`), `src/components/EditorToolbar.jsx` (`INSERT_IDS`), `src/utils/slashComplete.js` (~9 and ~54-55), `src/components/PageEditor.jsx` (`pickVideo`, insert handler, render the form; mirror `pickAccessRule` ~1057-1062, ~1131, ~2195)
- Modify: `docs/wikantik-pages/EditPageHelp.md` (~43, the Insert menu list), `docs/wikantik-pages/TextFormattingRules.md` (section IV Core Plugins, ~90-100: a `YouTube` entry with the syntax, params and one example)

**Interfaces:**
- Form fields: "YouTube address or video id" (required), "Title" (required), "Start at (seconds)" (optional), "Upload date" (optional, `YYYY-MM-DD`). Validation mirrors `YouTubeVideo` (id/URL host rules, 11-char id, integer ≥ 0, date). Put the id/URL parsing in `utils/youtube.js` (`videoIdFrom(input)`), shared with Task 3.
- `onInsert(text)` text: `[{YouTube id='ID' title='TITLE'}]()` with ` start='N'` / ` uploaded='YYYY-MM-DD'` only when given; a `'` or `\` in the title is backslash-escaped.

- [ ] **Step 1: Failing tests** — form: refuses a vimeo URL, a 10-char id, a blank title, start `1m`; inserts the exact text for a youtu.be URL + title with an apostrophe + start 90. Toolbar/slash tests include `insert-video` (extend `EditorToolbar.test.jsx` and the slash tests).
- [ ] **Step 2: Implement; vitest + eslint green; docs; commit** (`feat(editor): Insert video form for the YouTube plugin`).

### Task 5: Search engines see the video

**Files:**
- Modify: `wikantik-main/src/main/java/com/wikantik/ui/JsonLdEmitter.java` and/or `SemanticHeadRenderer.java` (find where the page's JSON-LD graph and the no-JS body fallback are built; ~212-230 for the fallback)
- Create: `wikantik-main/src/main/java/com/wikantik/plugin/YouTubeCalls.java` — `static List<YouTubeVideo> find( String markdownBody )`: finds `[{YouTube …}]` calls (with or without `()`) and parses their arguments with the plugin manager's own argument parser (`DefaultPluginManager.parseArgs`, make it reachable as a static helper if it is not), then `YouTubeVideo.fromParams`; a call that fails to parse is skipped with a `LOG.warn` naming the page-independent reason.
- Tests: `YouTubeCallsTest`, plus the existing JsonLdEmitter/SemanticHeadRenderer test classes.

- [ ] **Step 1: Failing tests** — `find` returns two videos for a body with two calls (one inside a list item), ignores a call inside a fenced code block and inline code, skips a malformed one. JSON-LD for a page with a call carrying `uploaded` contains a `VideoObject` with `name`, `thumbnailUrl`, `uploadDate` (`2026-11-30`), `embedUrl`, `url`; a call without `uploaded` adds none; a title with `"` and `</script>` is JSON-escaped so it cannot close the script element. The no-JS fallback shows a call as `<a href="WATCH_URL">TITLE</a>` (escaped) and never the raw `[{YouTube` text.
- [ ] **Step 2: Implement; green; check `preview_structured_data`'s tool test still passes** (`wikantik-admin-mcp` `PreviewStructuredDataTool*Test`); commit (`feat(seo): pages announce their YouTube videos as VideoObject`).

### Task 6: Agents learn the plugin

**Files:**
- Modify: `wikantik-admin-mcp/src/main/resources/wikantik-mcp-instructions.txt` (new `== Plugins ==` part: syntax, the four params, single quotes, title carries the words a reader would search for, `uploaded` makes search engines list the video); check whether `wikantik-mcp-core/src/test/resources/wikantik-mcp-instructions.txt` is a copy a test compares and keep it in step if so; run the instruction drift tests (`InstructionsRegistryDriftTest`, and find others that read the file).
- Modify: `wikantik-knowledge/src/main/java/com/wikantik/knowledge/mcp/KnowledgeMcpInitializer.java` `serverInstructions()` (~212): one sentence — `[{Name …}]()` in page text is a plugin call; `[{YouTube id='…' title='…'}]()` is a video at `https://www.youtube.com/watch?v=<id>`.
- Modify: `.claude/skills/wiki-content/SKILL.md` (a "Videos" part under authoring; and fix the line saying COEP blocks hot-linked third-party images — it no longer applies after Task 2, but keep the advice to use `upload_attachment` for images the page owns)
- Modify: `CHANGELOG.md` `[Unreleased]`: one entry for the plugin (syntax, click-to-play from youtube-nocookie, link without JS, editor Insert → Video, VideoObject with `uploaded`), one for the header change (COEP no longer sent; CSP `frame-src https://www.youtube-nocookie.com`; hot-linked images on other sites now load).

- [ ] **Step 1:** Edit; run `mvn test -pl wikantik-admin-mcp,wikantik-knowledge -am -Dtest='*Instructions*' -Dsurefire.failIfNoSpecifiedTests=false`; commit (`docs(mcp): agents learn the YouTube plugin`).
