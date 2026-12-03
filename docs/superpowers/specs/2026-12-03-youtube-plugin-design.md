# YouTube plugin — design

Status: owner chose the approach (on-page, click-to-play) on 2026-12-03 and handed every other decision to the
builder. The calls below marked *(builder)* are mine.

## Intent

The owner publishes informative videos on a YouTube channel. Editors and agents need one plain way to put a
video in a page so that readers can watch it there, and so that readers, agents and search engines can find the
video and the channel from the page. Discovery is the point: a video nobody can find is no improvement.

## Goals

1. `[{YouTube id='…' title='…'}]()` in a page shows the video's thumbnail with a play button; a click plays it
   in place. YouTube is contacted only for the thumbnail until the click.
2. Without JavaScript (agents, `?format=md`, feeds, crawlers that do not run scripts) the same page still carries
   a working link to the video with its title.
3. Editors find the plugin in the editor's Insert menu and slash menu; agents learn it from the MCP server
   instructions and the `wiki-content` skill.
4. A page with a video tells search engines about it (JSON-LD `VideoObject`) when enough is known.

## Non-goals

- Playlists, channels, live streams, other video hosts.
- Calling the YouTube API (no key, no server egress, no title look-up).
- Restricting the plugin to one channel.

## Approaches

| Approach | Trade-off |
|---|---|
| **Wiki plugin, server writes a link, the page turns it into a player — chosen by the owner** | Uses the existing plugin syntax; degrades to a link |
| Code fence (` ```youtube `) | Reuses fence machinery, but a video is not a drawing; a second syntax to learn |
| Auto-embed a pasted YouTube link | Least to learn; magic, and a link could never stay a link |

## Design

**Syntax.** Class `com.wikantik.plugin.YouTube`, found by the default plugin search path.

| Param | Required | Rule |
|---|---|---|
| `id` or `url` | one of them | `id` is 11 characters of `[A-Za-z0-9_-]`. `url` may be a `youtube.com/watch?v=`, `youtu.be/`, `youtube.com/shorts/`, `youtube.com/embed/` or `youtube-nocookie.com/embed/` address (http or https, with or without `www.`/`m.`); anything else is refused |
| `title` | yes | Plain text. It is the link text, the image's alt text and the player's title *(builder: required, because a video without a title helps no reader, agent or search engine)* |
| `start` | no | Whole seconds, 0 or more |
| `uploaded` | no | `YYYY-MM-DD`, the video's upload date. Needed for the `VideoObject` (search engines require it) |

Values are single-quoted (the plugin parser drops double-quoted ones). Bad input raises `PluginException`, which
the renderer shows as the usual plugin error.

**Server output** (survives `WikantikHtmlSanitizer` unchanged — no new allowed attributes):

```html
<figure class="wk-youtube">
  <a class="wk-youtube-link" href="https://www.youtube.com/watch?v=ID&amp;t=90s" title="TITLE">
    <img src="https://i.ytimg.com/vi/ID/hqdefault.jpg" alt="TITLE" width="480" height="360">
  </a>
  <figcaption><a href="https://www.youtube.com/watch?v=ID&amp;t=90s">TITLE</a> (YouTube)</figcaption>
</figure>
```

**Browser.** A `hydrateYouTube(root)` pass after the page HTML is injected (the same shape as `renderFences`) adds
a play button over each thumbnail. A plain click on the thumbnail or the button replaces the link with
`<iframe src="https://www.youtube-nocookie.com/embed/ID?autoplay=1&start=90&rel=0" referrerpolicy="strict-origin-when-cross-origin" allow="autoplay; encrypted-media; picture-in-picture; fullscreen" allowfullscreen title="TITLE">`
in a 16:9 box. A click with a modifier key, a middle click, and the caption link go to YouTube as links do now.
The id and start are read back from the link's `href`. *(builder: YouTube refuses embeds that arrive without a
referrer, so the iframe sets its referrer policy explicitly.)* A play is recorded with the existing analytics
`track` call.

**Headers.** `Cross-Origin-Embedder-Policy: require-corp` stops any cross-origin frame. It came with JSPWiki's
default OWASP header set; nothing in Wikantik needs cross-origin isolation (no `SharedArrayBuffer`, no COOP).
Its `web.xml` mapping is removed (the filter class stays). The CSP gains `frame-src https://www.youtube-nocookie.com`.
Side effect, accepted: images hot-linked from other sites, already allowed by `img-src https:`, now load.

**Editors.** An Insert-menu and slash-menu command "Video" opens a small form (URL or id, title, optional start and
upload date) and inserts the plugin call. The editor preview keeps its plugin chip. `EditPageHelp` and
`TextFormattingRules` document the plugin.

**Agents.** The admin MCP instructions get a short "Plugins" part with the syntax and rules; the knowledge MCP
instructions say that `[{Name …}]()` in page text is a plugin call and how to read a YouTube one; the `wiki-content`
skill gets the syntax and a note that the title should carry the words a reader would search for.

**Search engines.** For each YouTube call with an `uploaded` date, the page's JSON-LD carries a `VideoObject`
(`name`, `thumbnailUrl`, `uploadDate`, `embedUrl`, `url`). The no-JavaScript body fallback in
`SemanticHeadRenderer` shows the call as a link with its title instead of raw plugin text.

## Left to the builder

Class and function names beyond those above; CSS; the form's layout; how the JSON-LD scan reads plugin
parameters (it must reuse the plugin argument parser, not a second one).
