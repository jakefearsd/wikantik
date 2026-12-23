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
package com.wikantik.content;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Locale;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.wikantik.WikiContext;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.Engine;
import com.wikantik.api.spi.Wiki;
import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.api.managers.PageManager;
import com.wikantik.http.mvc.HttpController;
import com.wikantik.page.subsystem.PageSubsystemBridge;
import com.wikantik.core.subsystem.CoreSubsystemBridge;
import com.wikantik.util.BaseUrlResolver;
import com.wikantik.util.TextUtil;

import java.io.IOException;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TimeZone;

/**
 * Servlet that generates an Atom 1.0 feed of recent wiki articles.
 *
 * <p>Endpoint: {@code GET /feed.xml}
 *
 * <p>Query parameters:
 * <ul>
 *   <li>{@code count} - Maximum number of entries (default: 20, max: 100)</li>
 *   <li>{@code cluster} - Filter to articles in a specific frontmatter cluster</li>
 * </ul>
 *
 * <p>Each entry includes frontmatter-derived {@code <summary>} and {@code <category>} tags
 * when available.
 */
@RestController
@RequestMapping( "/feed.xml" )
public class AtomFeedServlet extends HttpController {

    private static final Logger LOG = LogManager.getLogger( AtomFeedServlet.class );

    private static final int DEFAULT_COUNT = 20;
    private static final int MAX_COUNT = 100;
    /** How many candidates to fetch per requested entry when post-query filters can drop entries. */
    private static final int FILTER_OVERFETCH = 5;
    private static final int FEED_SINCE_DAYS = 90;

    /** Property for explicit feed base URL (mirrors sitemap property pattern). */
    public static final String PROP_FEED_BASE_URL = "wikantik.feed.baseURL";

    private final Engine engine;
    private final String configuredBaseUrl;
    private final com.wikantik.ui.SeoPolicy seoPolicy;

    public AtomFeedServlet( final Engine engine ) {
        this.engine = engine;

        final Properties props = CoreSubsystemBridge.fromLegacyEngine( engine ).properties().asProperties();
        configuredBaseUrl = TextUtil.getStringProperty( props, PROP_FEED_BASE_URL, null );
        seoPolicy = com.wikantik.ui.SeoPolicy.fromProperties( props );

        LOG.info( "AtomFeedServlet initialized" );
    }

    @SuppressWarnings( "PMD.CloseResource" ) // PrintWriter from HttpServletResponse is container-managed; closing it is harmful.
    @GetMapping
    protected void doGet( final HttpServletRequest req, final HttpServletResponse resp )
            throws ServletException, IOException {

        LOG.debug( "Generating Atom feed" );

        final int count = parseCount( req.getParameter( "count" ) );
        final String cluster = req.getParameter( "cluster" );

        // Noindexed pages and the cluster filter are dropped after the query, so over-fetch when either applies;
        // the loop below still stops at {@code count} emitted entries.
        final boolean filtered = seoPolicy.hasNoindexClusters() || ( cluster != null && !cluster.isEmpty() );
        final RecentArticlesQuery query = new RecentArticlesQuery()
            .count( filtered ? Math.max( count * FILTER_OVERFETCH, MAX_COUNT ) : count )
            .sinceDays( FEED_SINCE_DAYS )
            .includeExcerpt( false );

        final Context context = Wiki.context().create( engine, req, WikiContext.VIEW );
        final RecentArticlesManager manager = CoreSubsystemBridge.fromLegacyEngine( engine ).recentArticlesManager();
        if ( manager == null ) {
            resp.sendError( HttpServletResponse.SC_SERVICE_UNAVAILABLE, "RecentArticlesManager not available" );
            return;
        }

        final List< ArticleSummary > articles = manager.getRecentArticles( context, query );
        final PageManager pageManager = PageSubsystemBridge.fromLegacyEngine( engine ).pages();
        final String baseUrl = BaseUrlResolver.resolve( engine, req, configuredBaseUrl );

        final SimpleDateFormat atomDate = new SimpleDateFormat( "yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT );
        atomDate.setTimeZone( TimeZone.getTimeZone( "UTC" ) );
        final String feedUpdated = determineFeedUpdated( articles, atomDate );

        resp.setContentType( "application/atom+xml" );
        resp.setCharacterEncoding( "UTF-8" );
        resp.setHeader( "Cache-Control", "public, max-age=300" );

        // Resolved per request: the service registers after servlets may be built. Absent means tokens stay verbatim.
        final com.wikantik.api.livevalues.LiveValues liveValues = com.wikantik.livevalues.LiveValuesLookup.of( engine );
        final PrintWriter out = resp.getWriter();
        writeFeedHeader( out, baseUrl, engine.getApplicationName(), cluster, feedUpdated );

        int emitted = 0;
        for ( final ArticleSummary article : articles ) {
            final Map< String, Object > metadata = resolveMetadata( pageManager, article );

            if ( seoPolicy.isNoindexMetadata( metadata ) ) {
                continue;
            }

            if ( cluster != null && !cluster.isEmpty() ) {
                final Object articleCluster = metadata.get( "cluster" );
                if ( articleCluster == null || !cluster.equals( articleCluster.toString() ) ) {
                    continue;
                }
            }

            if ( ++emitted > count ) {
                break;
            }

            writeEntry( out, article, metadata, baseUrl, feedUpdated, atomDate, liveValues );
        }

        out.println( "</feed>" );
        LOG.debug( "Atom feed generated with {} entries", emitted );
    }

    private static int parseCount( final String countParam ) {
        if ( countParam != null ) {
            try {
                return Math.min( Math.max( 1, Integer.parseInt( countParam ) ), MAX_COUNT );
            } catch ( final NumberFormatException e ) {
                LOG.debug( "Non-numeric count param '{}', using default {}", countParam, DEFAULT_COUNT );
            }
        }
        return DEFAULT_COUNT;
    }

    private static String determineFeedUpdated( final List< ArticleSummary > articles,
                                                 final SimpleDateFormat atomDate ) {
        if ( !articles.isEmpty() && articles.get( 0 ).getLastModified() != null ) {
            return atomDate.format( articles.get( 0 ).getLastModified() );
        }
        return atomDate.format( new java.util.Date() );
    }

    private static Map< String, Object > resolveMetadata( final PageManager pageManager,
                                                            final ArticleSummary article ) {
        if ( pageManager == null ) {
            return Map.of();
        }
        final String rawText = pageManager.getPureText( article.getName(), -1 );
        if ( rawText == null || rawText.isEmpty() ) {
            return Map.of();
        }
        return FrontmatterParser.parse( rawText ).metadata();
    }

    private static void writeFeedHeader( final PrintWriter out, final String baseUrl,
                                          final String appName, final String cluster,
                                          final String feedUpdated ) {
        out.println( "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" );
        out.println( "<feed xmlns=\"http://www.w3.org/2005/Atom\">" );
        out.println( "  <title>" + escapeXml( appName )
                + ( cluster != null ? " - " + escapeXml( cluster ) : "" ) + "</title>" );
        out.println( "  <link href=\"" + escapeXml( baseUrl ) + "\" rel=\"alternate\" />" );

        final String feedSelf = baseUrl + "/feed.xml"
                + ( cluster != null ? "?cluster=" + escapeXml( cluster ) : "" );
        out.println( "  <link href=\"" + escapeXml( feedSelf )
                + "\" rel=\"self\" type=\"application/atom+xml\" />" );
        out.println( "  <id>" + escapeXml( baseUrl ) + "/feed.xml</id>" );
        out.println( "  <updated>" + feedUpdated + "</updated>" );
        out.println( "  <generator>Wikantik</generator>" );
    }

    private static void writeEntry( final PrintWriter out, final ArticleSummary article,
                                     final Map< String, Object > metadata, final String baseUrl,
                                     final String feedUpdated, final SimpleDateFormat atomDate,
                                     final com.wikantik.api.livevalues.LiveValues liveValues ) {
        final String articleUrl = baseUrl + "/wiki/" + article.getName();
        final String updated = article.getLastModified() != null
                ? atomDate.format( article.getLastModified() )
                : feedUpdated;

        out.println( "  <entry>" );
        out.println( "    <title>" + escapeXml( article.getTitle() ) + "</title>" );
        out.println( "    <link href=\"" + escapeXml( articleUrl ) + "\" rel=\"alternate\" />" );
        out.println( "    <id>" + escapeXml( articleUrl ) + "</id>" );
        out.println( "    <updated>" + updated + "</updated>" );

        if ( article.getAuthor() != null && !article.getAuthor().isEmpty() ) {
            out.println( "    <author><name>" + escapeXml( article.getAuthor() ) + "</name></author>" );
        }

        final Object summary = metadata.get( "summary" );
        if ( summary != null && !summary.toString().isEmpty() ) {
            final String text = liveValues == null ? summary.toString() : liveValues.expandText( summary.toString() );
            out.println( "    <summary>" + escapeXml( text ) + "</summary>" );
        } else if ( article.getExcerpt() != null && !article.getExcerpt().isEmpty() ) {
            out.println( "    <summary>" + escapeXml( article.getExcerpt() ) + "</summary>" );
        }

        final Object tags = metadata.get( "tags" );
        if ( tags instanceof List< ? > tagList ) {
            for ( final Object tag : tagList ) {
                out.println( "    <category term=\"" + escapeXml( tag.toString() ) + "\" />" );
            }
        }

        out.println( "  </entry>" );
    }

    private static String escapeXml( final String input ) {
        if ( input == null ) {
            return "";
        }
        return input
            .replace( "&", "&amp;" )
            .replace( "<", "&lt;" )
            .replace( ">", "&gt;" )
            .replace( "\"", "&quot;" )
            .replace( "'", "&apos;" );
    }
}
