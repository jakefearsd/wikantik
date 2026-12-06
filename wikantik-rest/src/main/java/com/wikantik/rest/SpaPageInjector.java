/*
    Licensed to the Apache Software Foundation (ASF) under one
    or more contributor license agreements.  See the NOTICE file
    distributed with this work for additional information
    regarding copyright ownership.  The ASF licenses this file
    to you under the Apache License, Version 2.0 (the
    "License"); you may not use this file except in compliance
    with the License.  You may obtain a copy of the License at

       http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing,
    software distributed under the License is distributed on an
    "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
    KIND, either express or implied.  See the License for the
    specific language governing permissions and limitations
    under the License.
 */
package com.wikantik.rest;

import com.wikantik.api.core.Context;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.core.Session;
import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.api.frontmatter.ParsedPage;
import com.wikantik.api.identity.IdentityDisplay;
import com.wikantik.api.identity.PublicIdentity;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.pagegraph.PageType;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.acl.AclDirectiveText;
import com.wikantik.auth.identity.PublicIdentities;
import com.wikantik.auth.permissions.PermissionFilter;
import com.wikantik.page.subsystem.PageSubsystemBridge;
import com.wikantik.parser.markdown.ReaderText;
import com.wikantik.render.RenderingManager;
import com.wikantik.render.subsystem.RenderingSubsystemBridge;
import com.wikantik.ui.SemanticHeadRenderer;
import com.wikantik.util.BaseUrlResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Server-side rendering of one wiki page into the SPA shell: loads the page, renders its body, and splices the
 * semantic {@code <head>} fragment, no-JS body and JSON data island in. Reader's view only: access-rule
 * directives and {@code %%comments%%} are stripped before anything is emitted, because the document is served to
 * anonymous readers and crawlers and cached at the edge. When the engine or page is unavailable the shell is
 * returned unchanged. Logs under the filter's logger name.
 */
final class SpaPageInjector {

    private static final Logger LOG = LogManager.getLogger( SpaRoutingFilter.class );

    private final SpaEngineAccess access;

    SpaPageInjector( final SpaEngineAccess access ) {
        this.access = access;
    }

    /**
     *  Slugs of the pages in this page's cluster that {@code viewer} may view, when the page is a hub — used as the
     *  hub's JSON-LD {@code hasPart}.
     *
     *  <p>What a cluster contains is a fact held by the structural index, not by the hub's
     *  own frontmatter, so it has to be resolved here rather than derived from
     *  {@code related:}. The hub itself is excluded: a collection is not part of itself.
     *  The index lists every member, including pages the caller may not view (a page that also joins a private
     *  cluster, a member of a private sub-cluster), so the list is cut down to the caller's view: the hub's head then
     *  differs per viewer, which {@code SpaViewAccess.isViewerDependent} accounts for.</p>
     *
     *  <p>Returns an empty list for non-hubs and whenever the index is unavailable — the
     *  emitter then falls back to frontmatter {@code related}, so SSR never breaks or
     *  blocks on a warming index.</p>
     */
    private static java.util.List< String > hubMembers( final Engine eng, final Session viewer, final String pageName,
                                                         final ParsedPage parsed, final HttpServletRequest req ) {
        final Object type = parsed.metadata().get( "type" );
        if ( PageType.fromFrontmatter( type ) != PageType.HUB ) {
            return java.util.List.of();
        }
        // A hub declares exactly one cluster — its primary — even if the page also joins others.
        final String cluster = java.util.Objects.requireNonNullElse(
                com.wikantik.api.pagegraph.ClusterPath.primary( parsed.metadata().get( "cluster" ) ), "" );
        if ( cluster.isBlank() ) {
            return java.util.List.of();
        }
        try {
            final Object subs = req.getServletContext()
                                   .getAttribute( com.wikantik.WikiSubsystems.SERVLET_CONTEXT_ATTRIBUTE );
            if ( !( subs instanceof com.wikantik.WikiSubsystems ws ) || ws.pageGraph() == null ) {
                return java.util.List.of();
            }
            final com.wikantik.api.pagegraph.StructuralIndexService idx = ws.pageGraph().structuralIndexService();
            if ( idx == null ) {
                return java.util.List.of();
            }
            final java.util.List< String > members = idx.getCluster( cluster )
                      .map( d -> d.articles().stream()
                                  .map( com.wikantik.api.pagegraph.PageDescriptor::slug )
                                  .filter( s -> !s.equals( pageName ) )
                                  .toList() )
                      .orElseGet( java.util.List::of );
            final java.util.Set< String > viewable = viewer == null
                    ? java.util.Set.of() : new PermissionFilter( eng ).filterViewableQuietly( viewer, members );
            return members.stream().filter( viewable::contains ).toList();
        } catch ( final RuntimeException e ) {
            LOG.warn( "SpaRoutingFilter: hub membership unavailable for cluster '{}': {}",
                      cluster, e.getMessage() );
            return java.util.List.of();
        }
    }

    /**
     * The date search engines see as "modified": the stored content-changed date, which bulk frontmatter edits do
     * not move, else the page's file modification time (also the fallback when no service is wired or it fails).
     */
    private static java.util.Date contentChangedDate( final Engine eng, final Page page ) {
        try {
            final com.wikantik.seo.ContentDateService service =
                    com.wikantik.seo.ContentDateWiringHelper.serviceOf( eng );
            if ( service != null ) {
                final java.time.Instant changed = service.contentDate( page );
                if ( changed != null ) {
                    return java.util.Date.from( changed );
                }
            }
        } catch ( final RuntimeException ex ) {
            LOG.warn( "SpaRoutingFilter: content date lookup failed for '{}', using last-modified: {}",
                    page.getName(), ex.getMessage(), ex );
        }
        return page.getLastModified();
    }

    /**
     * Load the named page and inject its {@link SemanticHeadRenderer}-generated
     * semantic {@code <head>} fragment (meta tags, JSON-LD, feed autodiscovery)
     * and body fallback (no-JS heading + paragraphs) into the SPA index.html.
     *
     * <p>If the engine or page is not available, the index.html is returned
     * unchanged — the React app will still handle the route client-side and
     * show a 404 for missing pages.
     */
    String injectSemantic( final String indexHtml, final HttpServletRequest req,
                                     final HttpServletResponse resp, final String pageName,
                                     final String frontPageName, final Session viewer ) {
        final Engine eng = access.resolveEngine();
        if ( eng == null ) {
            return indexHtml;
        }
        final PageManager pm = pageManagerOrNull( eng, pageName );
        if ( pm == null ) {
            return indexHtml;
        }
        if ( !pm.wikiPageExists( pageName ) ) {
            // Missing page: still serve the SPA shell (React renders its NotFound
            // view) but with a 404 status, so crawlers drop the URL instead of
            // treating a 200 "page not found" screen as a Soft 404.
            // A slug the operator listed in wikantik.seo.gonePages answers 410 Gone, so crawlers drop it faster.
            resp.setStatus( access.seoPolicy( eng ).isGone( pageName )
                    ? HttpServletResponse.SC_GONE : HttpServletResponse.SC_NOT_FOUND );
            return indexHtml;
        }
        final LoadedPage loaded = loadPage( eng, pm, pageName );
        if ( loaded == null ) {
            return indexHtml;
        }
        final Page page = loaded.page();
        final String rawText = loaded.rawText();
        final java.util.Date modified = loaded.modified();
        // Parsed once and threaded through the head, body-fallback, and data-island
        // derivations below — those used to each re-parse the same frontmatter.
        final String visibleText = ReaderText.withoutComments( AclDirectiveText.strip( rawText == null ? "" : rawText ) );
        // The head, the no-JS body fallback and the JSON data island all carry page text, and access-rule
        // directives name people by login. None of them needs the directives (the SPA's editor re-fetches the
        // raw text through GET /api/pages, which keeps them for editors), so none gets them. Nor do they get
        // %%comments%%: this document is served to anonymous readers and crawlers and cached at the edge, so it is
        // always a reader's view. The render below still starts from rawText: the renderer consumes both itself.
        // Summary and body expand here (the only places tokens live): the head, the body fallback and the island's
        // content must all show what a crawler or reader should see. The editor re-fetches raw text via /api/pages.
        final ParsedPage parsed = com.wikantik.livevalues.LiveFrontmatter.expandForReaders(
                FrontmatterParser.parse( visibleText ), com.wikantik.livevalues.LiveValuesLookup.of( eng ) );
        final String baseUrl = BaseUrlResolver.resolve( eng, req, null );
        final String appName = eng.getApplicationName();
        final boolean noindex = access.seoPolicy( eng ).isNoindexMetadata( parsed.metadata() );
        if ( noindex ) {
            resp.setHeader( "X-Robots-Tag", "noindex" );
        }
        final String head = SemanticHeadRenderer.renderHead( pageName, parsed, baseUrl, appName, modified,
                                                              hubMembers( eng, viewer, pageName, parsed, req ), frontPageName,
                                                              noindex );
        // Full flexmark render of the body, reused for BOTH the no-JS #root body
        // and the JSON data island (rendered once). Falls back to the lightweight
        // no-JS fragment if the full render is unavailable. Putting real rendered
        // HTML in #root means non-JS crawlers get proper content (tables, lists,
        // headings) instead of raw markdown text.
        final String contentHtml = renderContentHtml( eng, req, page, pageName, rawText );
        final String rootBody = ( contentHtml != null && !contentHtml.isBlank() )
                ? contentHtml
                : SemanticHeadRenderer.renderBodyFragment( pageName, parsed );

        // Inject a JSON data island so the React reader renders immediately from
        // the SSR data instead of refetching /api/pages on mount. A crawler's JS
        // renderer may skip that fetch (or it may be slow), leaving an empty
        // "Loading…" DOM that Google classifies as Soft 404. Seeding from the
        // island keeps content on screen for the first paint and for crawlers.
        // See PageView.jsx + useApi.js (initialData).
        final String island = buildPageIsland( pageName, parsed, contentHtml, PublicIdentities.forEngine( eng ) );
        return SpaShellHtml.assembleDocument( indexHtml, head, rootBody, island );
    }

    /** The page as read for server-side rendering; see {@link #loadPage}. */
    private record LoadedPage( Page page, String rawText, java.util.Date modified ) { }

    /** The page manager, or {@code null} when it (or its lookup) is unavailable — callers then serve the plain shell. */
    private static PageManager pageManagerOrNull( final Engine eng, final String pageName ) {
        try {
            return PageSubsystemBridge.fromLegacyEngine( eng ).pages();
        } catch ( final RuntimeException ex ) {
            LOG.warn( "SpaRoutingFilter: PageManager lookup failed for '{}': {}",
                    pageName, ex.getMessage() );
            return null;
        }
    }

    /** Load the page, its raw text and its content-changed date; {@code null} when it vanished or any read failed. */
    private static LoadedPage loadPage( final Engine eng, final PageManager pm, final String pageName ) {
        try {
            final Page page = pm.getPage( pageName );
            if ( page == null ) {
                return null;
            }
            final String rawText = pm.getPureText( page );
            return new LoadedPage( page, rawText, contentChangedDate( eng, page ) );
        } catch ( final RuntimeException ex ) {
            LOG.warn( "SpaRoutingFilter: failed to load page '{}': {}", pageName, ex.getMessage() );
            return null;
        }
    }

    /** Gson with default HTML-escaping on, so serialized output contains no
     *  literal {@code </script>} and is safe to embed in an inline script. */
    private static final com.google.gson.Gson ISLAND_GSON = new com.google.gson.Gson();

    /**
     * Render the full page body to HTML via the flexmark pipeline (same output as
     * {@code GET /api/pages/{name}?render=true}). Returns {@code null} on failure,
     * letting callers fall back to the lightweight no-JS fragment.
     */
    private static String renderContentHtml( final Engine eng, final HttpServletRequest req,
                                             final Page page, final String pageName, final String rawText ) {
        try {
            final RenderingManager rm = RenderingSubsystemBridge.fromLegacyEngine( eng ).renderingManager();
            final Context ctx = Wiki.context().create( eng, req, page );
            return rm.textToHTML( ctx, rawText );
        } catch ( final Exception rex ) {
            LOG.warn( "SpaRoutingFilter: content render failed for '{}': {}", pageName, rex.getMessage() );
            return null;
        }
    }

    /**
     * Build the {@code window.__WIKANTIK_PAGE__} data island from the precomputed
     * {@code contentHtml} (name, content, contentHtml, metadata) so the client can
     * seed its initial state without a render-critical network fetch. Returns
     * {@code null} on failure (the SPA then falls back to its normal fetch).
     *
     * <p>The island is served before the SPA knows who is viewing, so its {@code metadata} is what a reader who cannot
     * edit would get from {@code GET /api/pages}: {@code author} and {@code verified_by} that are logins become display
     * names. An editor re-fetches the raw metadata through the API, which is what the editor round-trips.
     */
    private static String buildPageIsland( final String pageName, final ParsedPage parsed,
                                           final String contentHtml, final PublicIdentity identity ) {
        try {
            final java.util.Map< String, Object > island = new java.util.LinkedHashMap<>();
            island.put( "name", pageName );
            island.put( "content", parsed.body() );
            island.put( "contentHtml", contentHtml );
            island.put( "metadata", IdentityDisplay.frontmatter( identity, parsed.metadata() ) );
            // Same shape as GET /api/pages: readers take the summary from resolved.summary, falling back to metadata.
            if ( parsed.metadata().get( "summary" ) instanceof String summary ) {
                island.put( "resolved", java.util.Map.of( "summary", summary ) );
            }
            island.put( "exists", true );
            return "<script>window.__WIKANTIK_PAGE__=" + ISLAND_GSON.toJson( island ) + ";</script>";
        } catch ( final RuntimeException ex ) {
            LOG.warn( "SpaRoutingFilter: data-island build failed for '{}': {}", pageName, ex.getMessage() );
            return null;
        }
    }
}
