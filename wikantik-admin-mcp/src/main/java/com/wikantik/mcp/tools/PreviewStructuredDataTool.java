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
package com.wikantik.mcp.tools;

import com.wikantik.mcp.AbstractMcpTool;

import io.modelcontextprotocol.spec.McpSchema;
import com.wikantik.api.core.Page;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.api.frontmatter.ParsedPage;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.pagegraph.PageType;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Function;

/**
 * Read-only MCP tool that previews what structured data a page's frontmatter
 * produces in the HTML output layer. Shows meta tags, Open Graph, JSON-LD,
 * breadcrumbs, Atom feed, and News Sitemap eligibility — the feedback loop
 * so agents can see the SEO impact of their metadata before moving on.
 */
public class PreviewStructuredDataTool extends AbstractMcpTool {

    private static final org.apache.logging.log4j.Logger LOG =
            org.apache.logging.log4j.LogManager.getLogger( PreviewStructuredDataTool.class );

    public static final String TOOL_NAME = "preview_structured_data";

    // Keep in sync with NEWS_CUTOFF_DAYS
    private static final int NEWS_CUTOFF_DAYS = 2;

    private final PageManager pageManager;
    private final String applicationName;
    private final String baseUrl;

    private final Function< Page, Instant > contentDates;
    private final java.util.function.Supplier< com.wikantik.api.livevalues.LiveValues > liveValues;

    public PreviewStructuredDataTool( final PageManager pageManager, final String applicationName,
                                      final String baseUrl ) {
        this( pageManager, applicationName, baseUrl, null );
    }

    public PreviewStructuredDataTool( final PageManager pageManager, final String applicationName,
                                      final String baseUrl, final Function< Page, Instant > contentDates ) {
        this( pageManager, applicationName, baseUrl, contentDates, null );
    }

    /**
     * @param contentDates the page's content-changed date (what the live page publishes as {@code dateModified}
     *                     and what the news sitemap tests for recency); null, or a null result, means the page's
     *                     file modification time
     */
    public PreviewStructuredDataTool( final PageManager pageManager, final String applicationName,
                                      final String baseUrl, final Function< Page, Instant > contentDates,
                                      final java.util.function.Supplier< com.wikantik.api.livevalues.LiveValues > liveValues ) {
        this.liveValues = liveValues;
        this.pageManager = pageManager;
        this.applicationName = applicationName;
        this.baseUrl = baseUrl;
        this.contentDates = contentDates;
    }

    /** The date the live page publishes as modified: the content-changed date, else the file mtime. */
    private Instant changedAt( final Page page ) {
        Instant stored = null;
        if ( contentDates != null ) {
            try {
                stored = contentDates.apply( page );
            } catch ( final RuntimeException e ) {
                LOG.warn( "Content date lookup failed for page '{}', using file modification time: {}",
                        page.getName(), e.getMessage(), e );
            }
        }
        if ( stored != null ) {
            return stored;
        }
        return page.getLastModified() == null ? null : page.getLastModified().toInstant();
    }

    @Override
    public String name() {
        return TOOL_NAME;
    }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > properties = new LinkedHashMap<>();
        properties.put( "slug", Map.of(
                "type", "string",
                "description", "Page name to preview structured data for",
                "examples", List.of( "HybridRetrieval" )
        ) );

        final Map< String, Object > outputSchema = new LinkedHashMap<>();
        outputSchema.put( "type", "object" );
        outputSchema.put( "examples", List.of( Map.of(
                "pageName", "HybridRetrieval",
                "exists", true,
                "metaDescription", "Hybrid Retrieval — BM25 + dense + graph-aware rerank with fail-closed BM25 fallback.",
                "metaKeywords", "retrieval, search, agents",
                "openGraph", Map.of(
                        "og:title", "Hybrid Retrieval",
                        "og:type", "article",
                        "og:url", "https://wiki.example.com/HybridRetrieval"
                ),
                "googleNewsEligible", false
        ) ) );

        return SlugToolSupport.singleSlugToolDefinition( TOOL_NAME, properties,
                "Preview what structured data a page's frontmatter metadata produces " +
                        "in the HTML output: meta tags, Open Graph, JSON-LD, breadcrumbs, Atom feed " +
                        "inclusion, and Google News Sitemap eligibility. Use to verify SEO impact " +
                        "before moving on.",
                outputSchema );
    }

    @Override
    protected McpSchema.CallToolResult doExecute( final Map< String, Object > arguments ) throws Exception {
        final String pageName = McpToolUtils.pageSlug( arguments );
        if ( pageName == null || pageName.isBlank() ) {
            return SlugToolSupport.blankSlugError( "Missing required parameter: slug" );
        }

        final Page page = pageManager.getPage( pageName );
        if ( page == null ) {
            final Map< String, Object > result = new LinkedHashMap<>();
            result.put( "pageName", pageName );
            result.put( "exists", false );
            result.put( "error", "Page does not exist" );
            return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, result );
        }

        final String rawText = pageManager.getPureText( pageName, PageProvider.LATEST_VERSION );
        final ParsedPage parsed = com.wikantik.livevalues.LiveFrontmatter.expandSummary(
                FrontmatterParser.parse( rawText != null ? rawText : "" ),
                liveValues == null ? null : liveValues.get() );
        final Map< String, Object > metadata = parsed.metadata();

        final String appName = applicationName;
        final String normalizedBaseUrl = normalizeBaseUrl( baseUrl );

        final String summary = getStringField( metadata, "summary" );
        final String pageType = getStringField( metadata, "type" );
        final String cluster = getStringField( metadata, "cluster" );
        final String date = getStringField( metadata, "date" );
        final List< String > tags = getListField( metadata, "tags" );
        final List< String > related = getListField( metadata, "related" );
        final boolean isHub = PageType.fromFrontmatter( pageType ) == PageType.HUB;

        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "pageName", pageName );
        result.put( "exists", true );

        // Meta description
        result.put( "metaDescription", buildMetaDescription( pageName, appName, summary ) );

        // Meta keywords
        if ( !tags.isEmpty() ) {
            result.put( "metaKeywords", String.join( ", ", tags ) );
        }

        // Open Graph
        result.put( "openGraph", buildOpenGraph( pageName, appName, summary, tags ) );

        // JSON-LD
        final Map< String, Object > jsonLd = buildJsonLd(
                new JsonLdFacts( pageName, summary, tags, date, cluster, related, isHub ), normalizedBaseUrl );
        final Instant changed = changedAt( page );
        if ( changed != null ) {
            jsonLd.put( "dateModified", DATE_MODIFIED.format( changed ) );
        }
        result.put( "jsonLd", jsonLd );

        // Breadcrumb (clustered non-hub pages only)
        if ( cluster != null && !isHub ) {
            result.put( "breadcrumbList", List.of( "Home", cluster, pageName ) );
        }

        // Atom feed
        result.put( "atomFeed", buildAtomFeed( summary, tags ) );

        // News sitemap eligibility
        result.put( "newsSitemap", buildNewsSitemap( changed, tags, metadata ) );

        // Warnings — literally the same checks as seo_readiness, not a copy of them.
        result.put( "warnings", buildWarnings( pageName, metadata, page, summary ) );

        return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, result );
    }

    private Map< String, Object > buildMetaDescription( final String pageName, final String appName,
                                                          final String summary ) {
        final Map< String, Object > desc = new LinkedHashMap<>();
        if ( summary != null ) {
            desc.put( "text", summary );
            desc.put( "source", "frontmatter_summary" );
            desc.put( "length", summary.length() );
        } else {
            final String fallback = pageName + " - " + appName + " wiki page.";
            desc.put( "text", fallback );
            desc.put( "source", "generic_fallback" );
            desc.put( "length", fallback.length() );
        }
        return desc;
    }

    private Map< String, Object > buildOpenGraph( final String pageName, final String appName,
                                                    final String summary, final List< String > tags ) {
        final Map< String, Object > og = new LinkedHashMap<>();
        og.put( "title", pageName + " - " + appName );
        og.put( "type", "article" );
        og.put( "description", summary != null ? summary : pageName + " - A page on " + appName + "." );
        if ( !tags.isEmpty() ) {
            og.put( "articleTags", tags );
        }
        return og;
    }

    /**
     * The frontmatter-derived facts the JSON-LD block is computed from; grouped so {@code buildJsonLd} takes
     * one value rather than seven loose parameters whose order is easy to transpose (several are Strings).
     * A null {@code summary}, {@code date} or {@code cluster} means the field is absent; the lists are never null.
     */
    private record JsonLdFacts( String pageName, String summary, List< String > tags, String date,
                                String cluster, List< String > related, boolean isHub ) {
    }

    private Map< String, Object > buildJsonLd( final JsonLdFacts f, final String baseUrl ) {
        final String pageName = f.pageName();
        final String summary = f.summary();
        final List< String > tags = f.tags();
        final String date = f.date();
        final String cluster = f.cluster();
        final boolean isHub = f.isHub();
        final Map< String, Object > ld = new LinkedHashMap<>();
        ld.put( "@type", isHub ? "CollectionPage" : "Article" );
        ld.put( "headline", pageName );

        if ( summary != null ) {
            ld.put( "description", summary );
        }
        if ( !tags.isEmpty() ) {
            ld.put( "keywords", String.join( ", ", tags ) );
        }
        if ( date != null ) {
            ld.put( "datePublished", date );
        }
        if ( cluster != null ) {
            ld.put( "articleSection", cluster );
        }

        addRelations( ld, f, baseUrl );

        return ld;
    }

    /**
     * Adds the relation properties, which differ by page kind: a hub lists its related pages as {@code hasPart},
     * while a non-hub page names its cluster in {@code isPartOf} and links its related pages as {@code relatedLink}.
     * Mirrors what the published JSON-LD emitter does for the same page.
     */
    private static void addRelations( final Map< String, Object > ld, final JsonLdFacts f, final String baseUrl ) {
        final List< String > related = f.related();
        if ( f.isHub() ) {
            if ( !related.isEmpty() ) {
                final List< Map< String, String > > parts = new ArrayList<>();
                for ( final String rel : related ) {
                    parts.add( Map.of( "@type", "Article", "name", rel,
                            "url", baseUrl + "/wiki/" + rel ) );
                }
                ld.put( "hasPart", parts );
            }
            return;
        }
        if ( f.cluster() != null ) {
            ld.put( "isPartOf", Map.of( "@type", "CollectionPage", "name", f.cluster() ) );
        }
        if ( !related.isEmpty() ) {
            final List< String > links = new ArrayList<>();
            for ( final String rel : related ) {
                links.add( baseUrl + "/wiki/" + rel );
            }
            ld.put( "relatedLink", links );
        }
    }

    private Map< String, Object > buildAtomFeed( final String summary, final List< String > tags ) {
        final Map< String, Object > atom = new LinkedHashMap<>();
        atom.put( "included", true );
        atom.put( "hasSummary", summary != null );
        if ( !tags.isEmpty() ) {
            atom.put( "categoryTags", tags );
        }
        return atom;
    }

    private Map< String, Object > buildNewsSitemap( final Instant changed, final List< String > tags,
                                                      final Map< String, Object > metadata ) {
        final Map< String, Object > news = new LinkedHashMap<>();

        if ( tags.isEmpty() ) {
            news.put( "eligible", false );
            news.put( "reason", "No tags — pages without frontmatter tags never appear in News Sitemap" );
            return news;
        }

        if ( metadata.isEmpty() ) {
            news.put( "eligible", false );
            news.put( "reason", "No frontmatter metadata" );
            return news;
        }

        final long cutoffMillis = System.currentTimeMillis()
                - ( ( long ) NEWS_CUTOFF_DAYS * 24 * 60 * 60 * 1000 );
        if ( changed != null && changed.toEpochMilli() >= cutoffMillis ) {
            news.put( "eligible", true );
            news.put( "reason", "Has tags and modified within " + NEWS_CUTOFF_DAYS + " days" );
        } else {
            news.put( "eligible", false );
            news.put( "reason", "Page not modified within the last " + NEWS_CUTOFF_DAYS + " days" );
        }

        return news;
    }

    /**
     * Builds the SEO warning list by running the shared {@link PageChecks#SEO_CHECKS}
     * strategies — the exact set {@code verify_pages}' {@code seo_readiness} runs.
     *
     * <p>This method used to re-implement those five rules inline, and had drifted: a
     * whitespace-only summary was reported as a 3-character "too short" summary rather
     * than a missing one, and the no-tags wording had diverged. {@code SeoWarningParityTest}
     * now holds the two surfaces together.
     *
     * <p>The one addition over {@code seo_readiness} is deliberate: {@link PageChecks}
     * only ever emits problems, but a preview is often opened precisely to confirm a
     * summary is the right length, so an in-range summary gets a positive line here.
     */
    private List< String > buildWarnings( final String pageName, final Map< String, Object > metadata,
                                          final Page page, final String summary ) {
        final PageCheckContext ctx =
            new PageCheckContext( pageName, metadata, "", page, pageManager );

        final List< String > warnings = new ArrayList<>();
        for ( final PageCheck check : PageChecks.SEO_CHECKS ) {
            for ( final PageCheckResult result : check.check( ctx ) ) {
                warnings.add( result.detail() );
            }
        }

        if ( summary != null ) {
            final int len = summary.strip().length();
            if ( len >= 50 && len <= 160 ) {
                warnings.add( "Summary is " + len + " chars (good: 50-160 range)" );
            }
        }

        return warnings;
    }

    // Same shape JsonLdEmitter publishes for dateModified.
    private static final DateTimeFormatter DATE_MODIFIED =
            DateTimeFormatter.ofPattern( "yyyy-MM-dd'T'HH:mm:ss'Z'" ).withZone( ZoneOffset.UTC );

    private static final DateTimeFormatter ISO_DATE = DateTimeFormatter.ofPattern( "yyyy-MM-dd" );

    private static String getStringField( final Map< String, Object > metadata, final String key ) {
        final Object val = metadata.get( key );
        if ( val == null ) {
            return null;
        }
        // SnakeYAML parses ISO dates as java.util.Date — convert back to string.
        // ZoneOffset.UTC, not systemDefault(): SnakeYAML anchors a bare `date: 2026-03-15`
        // at UTC midnight, so reading it back in a zone west of Greenwich reports the
        // previous day. This preview is what a curator checks their structured data
        // against, so it must show the same date PageSeoModel will publish.
        if ( val instanceof java.util.Date dateVal ) {
            return ISO_DATE.format( dateVal.toInstant().atZone( ZoneOffset.UTC ).toLocalDate() );
        }
        return val.toString();
    }

    @SuppressWarnings( "unchecked" )
    private static List< String > getListField( final Map< String, Object > metadata, final String key ) {
        final Object val = metadata.get( key );
        if ( val instanceof List< ? > list && !list.isEmpty() ) {
            final List< String > result = new ArrayList<>();
            for ( final Object item : list ) {
                result.add( item.toString() );
            }
            return result;
        }
        return List.of();
    }

    private static String normalizeBaseUrl( final String baseUrl ) {
        if ( baseUrl == null ) {
            return "http://localhost";
        }
        return baseUrl.endsWith( "/" ) ? baseUrl.substring( 0, baseUrl.length() - 1 ) : baseUrl;
    }
}
