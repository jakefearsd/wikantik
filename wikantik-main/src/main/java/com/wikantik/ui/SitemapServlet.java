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
package com.wikantik.ui;

import java.io.IOException;
import java.io.PrintWriter;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.api.core.Attachment;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.ContextEnum;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.api.spi.Wiki;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.auth.AuthorizationManager;
import com.wikantik.auth.permissions.PagePermission;
import com.wikantik.auth.subsystem.AuthSubsystemBridge;
import com.wikantik.api.managers.SystemPageRegistry;
import com.wikantik.core.subsystem.CoreSubsystemBridge;
import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.api.frontmatter.ParsedPage;
import com.wikantik.api.managers.PageManager;
import com.wikantik.page.subsystem.PageSubsystemBridge;
import com.wikantik.providers.CachingProvider;
import com.wikantik.url.URLConstructor;
import com.wikantik.util.BaseUrlResolver;
import com.wikantik.util.TextUtil;

/**
 * Servlet that generates a sitemap.xml file for search engine indexing.
 * <p>
 * The sitemap follows the Sitemap Protocol (https://www.sitemaps.org/protocol.html)
 * and includes the Google Image Sitemap extension for image attachments.
 * </p>
 * <p>
 * Note: This implementation only includes {@code <loc>} and {@code <lastmod>} fields.
 * The {@code <changefreq>} and {@code <priority>} fields are intentionally omitted
 * as Google has confirmed they ignore these values.
 * </p>
 * <p>
 * Menu pages (LeftMenu, LeftMenuFooter, TitleBox, etc.) are automatically excluded
 * from the sitemap as they are not primary content pages.
 * </p>
 * <p>
 * When running behind a reverse proxy that terminates SSL (like cloudflared, nginx,
 * or a load balancer), the sitemap URLs may incorrectly use http:// instead of https://.
 * Use the {@link #PROP_SITEMAP_BASE_URL} property to explicitly set the base URL.
 * </p>
 *
 * @see <a href="https://developers.google.com/search/docs/crawling-indexing/sitemaps/build-sitemap">Google Sitemap Documentation</a>
 * @see <a href="https://developers.google.com/search/docs/crawling-indexing/sitemaps/image-sitemaps">Google Image Sitemap Documentation</a>
 */
public class SitemapServlet extends HttpServlet {

    private static final long serialVersionUID = 1L;
    private static final Logger LOG = LogManager.getLogger( SitemapServlet.class );

    /**
     * Property name for explicit sitemap base URL configuration.
     * <p>
     * When JSPWiki runs behind a reverse proxy that terminates SSL, use this property
     * to explicitly set the base URL for sitemap generation with the correct protocol.
     * </p>
     * <p>
     * Example: {@code wikantik.sitemap.baseURL = https://wiki.example.com/JSPWiki}
     * </p>
     * <p>
     * If not set, the base URL is derived from the incoming request, which works
     * correctly when JSPWiki handles SSL directly.
     * </p>
     */
    public static final String PROP_SITEMAP_BASE_URL = "wikantik.sitemap.baseURL";

    /** Sitemap namespace */
    private static final String SITEMAP_NS = "http://www.sitemaps.org/schemas/sitemap/0.9";

    /** Google Image sitemap namespace */
    private static final String IMAGE_NS = "http://www.google.com/schemas/sitemap-image/1.1";

    /** Google News sitemap namespace */
    private static final String NEWS_NS = "http://www.google.com/schemas/sitemap-news/0.9";

    /** Pages modified within this many days get a news:news element. */
    public static final int NEWS_CUTOFF_DAYS = 2;

    private transient Engine engine;
    private transient SystemPageRegistry systemPageRegistry;
    private String configuredBaseUrl;
    private transient SeoPolicy seoPolicy = SeoPolicy.none();

    /** Default constructor used by the servlet container. */
    public SitemapServlet() {
    }

    /**
     * Package-private constructor that accepts dependencies directly, allowing unit tests
     * to inject mocks without booting a full engine via {@link #init}.
     */
    SitemapServlet( final Engine engine, final SystemPageRegistry systemPageRegistry, final String configuredBaseUrl ) {
        this.engine = engine;
        this.systemPageRegistry = systemPageRegistry;
        this.configuredBaseUrl = configuredBaseUrl;
    }

    /** Package-private constructor for tests that need an explicit {@link SeoPolicy}. */
    SitemapServlet( final Engine engine, final SystemPageRegistry systemPageRegistry, final String configuredBaseUrl,
                    final SeoPolicy seoPolicy ) {
        this( engine, systemPageRegistry, configuredBaseUrl );
        this.seoPolicy = seoPolicy;
    }

    @Override
    public void init( final ServletConfig config ) throws ServletException {
        super.init( config );
        engine = Wiki.engine().find( config );
        systemPageRegistry = CoreSubsystemBridge.fromLegacyEngine( engine ).systemPageRegistry();

        // Check for configured sitemap base URL
        final Properties props = CoreSubsystemBridge.fromLegacyEngine( engine ).properties().asProperties();
        configuredBaseUrl = TextUtil.getStringProperty( props, PROP_SITEMAP_BASE_URL, null );
        seoPolicy = SeoPolicy.fromProperties( props );

        if ( configuredBaseUrl != null && !configuredBaseUrl.isBlank() ) {
            LOG.info( "SitemapServlet initialized with configured baseURL: {}", configuredBaseUrl );
        } else {
            LOG.info( "SitemapServlet initialized (baseURL will be derived from request)" );
        }
    }

    @SuppressWarnings( "PMD.CloseResource" ) // PrintWriter from HttpServletResponse is container-managed; closing it is harmful.
    @Override
    protected void doGet( final HttpServletRequest req, final HttpServletResponse resp )
            throws ServletException, IOException {

        LOG.debug( "Generating sitemap.xml" );

        // Get all pages directly from the filesystem provider, bypassing the cache.
        // This is intentional: sitemap generation is a low-volume, correctness-critical
        // operation where the filesystem is the source of truth. The cache layer can
        // return stale or empty results after TTL expiration, which would cause
        // search engines to see an incomplete sitemap.
        final PageManager pageManager = PageSubsystemBridge.fromLegacyEngine( engine ).pages();
        final PageProvider filesystemProvider = getFilesystemProvider( pageManager );
        final Collection<Page> allPages;
        try {
            allPages = filesystemProvider.getAllPages();
        } catch ( final com.wikantik.api.exceptions.ProviderException e ) {
            LOG.error( "Error retrieving pages for sitemap: {}", e.getMessage() );
            resp.sendError( HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Error generating sitemap" );
            return;
        }

        // Filter pages: exclude menu pages and check permissions
        final AuthorizationManager authManager = AuthSubsystemBridge.fromLegacyEngine( engine ).authorization();
        final Context context = Wiki.context().create( engine, req, ContextEnum.PAGE_VIEW.getRequestContext() );

        final List<Page> publicPages = allPages.stream()
            .filter( page -> !isExcludedPage( page.getName() ) )
            .filter( page -> {
                try {
                    final PagePermission permission = new PagePermission( page, PagePermission.VIEW_ACTION );
                    return authManager.isPermitted( context.getWikiSession(), permission );
                } catch ( final Exception e ) {
                    LOG.debug( "Error checking permission for page {}: {}", page.getName(), e.getMessage() );
                    return false;
                }
            } )
            .filter( page -> !seoPolicy.isNoindexed( pageManager, page ) )
            .toList();

        LOG.info( "Filtered {} public pages from {} total pages", publicPages.size(), allPages.size() );

        // Generate XML output
        resp.setContentType( "application/xml" );
        resp.setCharacterEncoding( "UTF-8" );

        final PrintWriter out = resp.getWriter();
        out.println( "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" );
        out.println( "<urlset xmlns=\"" + SITEMAP_NS + "\"" );
        out.println( "        xmlns:image=\"" + IMAGE_NS + "\"" );
        out.println( "        xmlns:news=\"" + NEWS_NS + "\">" );

        // Compute news cutoff date (pages modified within NEWS_CUTOFF_DAYS get news extension)
        final long newsCutoffMillis = System.currentTimeMillis() - ( NEWS_CUTOFF_DAYS * 24L * 60 * 60 * 1000 );
        final String appName = engine.getApplicationName();

        final DateTimeFormatter dateFormat = DateTimeFormatter.ofPattern( "yyyy-MM-dd", Locale.ROOT );
        final URLConstructor urlConstructor = com.wikantik.core.subsystem.CoreSubsystemBridge.fromLegacyEngine( engine ).urlConstructor();
        final AttachmentManager attachmentManager = PageSubsystemBridge.fromLegacyEngine( engine ).attachments();

        // Build fully qualified base URL using shared 3-tier resolution
        final String baseUrl = BaseUrlResolver.resolve( engine, req, configuredBaseUrl );

        final String frontPage = engine.getFrontPage();
        final SitemapContentDates contentDates = SitemapContentDates.load( engine );

        for ( final Page page : publicPages ) {
            final Instant changed = contentDates.changedInstant( page );
            // Get page URL from URLConstructor - this already includes the base URL
            final String pageUrl = urlConstructor.makeURL(
                ContextEnum.PAGE_VIEW.getRequestContext(),
                page.getName(),
                null
            );

            // The URLConstructor returns a full URL, but we need to ensure it uses
            // the correct base URL (especially for HTTPS behind proxy)
            final String finalUrl = SitemapXml.fixBaseUrl( pageUrl, baseUrl );

            // The front page's canonical URL is the site root, not /wiki/{frontPage}.
            final String locUrl = page.getName().equals( frontPage ) ? baseUrl + "/" : finalUrl;

            out.println( "  <url>" );
            out.println( "    <loc>" + SitemapXml.escapeXml( locUrl ) + "</loc>" );

            if ( changed != null ) {
                out.println( "    <lastmod>" + dateFormat.format( changed.atZone( ZoneOffset.UTC ).toLocalDate() ) + "</lastmod>" );
            }

            // Add image entries for image attachments
            // Note: changefreq and priority are intentionally omitted as Google ignores them
            writeImageEntries( out, page, baseUrl, attachmentManager );

            // Add Google News extension for recently modified pages that have frontmatter tags
            if ( changed != null && changed.toEpochMilli() >= newsCutoffMillis ) {
                writeNewsEntryIfTagged( out, page, changed, pageManager, appName, dateFormat );
            }

            out.println( "  </url>" );
        }

        out.println( "</urlset>" );

        LOG.debug( "Sitemap generated with {} pages", publicPages.size() );
    }

    /**
     * Writes image:image entries for any image attachments on the page.
     *
     * @param out the PrintWriter to write to
     * @param page the page to check for attachments
     * @param baseUrl the base URL for building attachment URLs
     * @param attachmentManager the attachment manager
     */
    private void writeImageEntries( final PrintWriter out, final Page page,
                                    final String baseUrl, final AttachmentManager attachmentManager ) {
        if ( attachmentManager == null || !attachmentManager.attachmentsEnabled() ) {
            return;
        }

        try {
            final List<Attachment> attachments = attachmentManager.listAttachments( page );
            for ( final Attachment attachment : attachments ) {
                if ( SitemapXml.isImageAttachment( attachment.getFileName() ) ) {
                    final String attachmentUrl = SitemapXml.buildAttachmentUrl( baseUrl, attachment );
                    out.println( "    <image:image>" );
                    out.println( "      <image:loc>" + SitemapXml.escapeXml( attachmentUrl ) + "</image:loc>" );
                    out.println( "    </image:image>" );
                }
            }
        } catch ( final Exception e ) {
            LOG.debug( "Error listing attachments for page {}: {}", page.getName(), e.getMessage() );
        }
    }

    /**
     * Writes a Google News Sitemap extension element for a recently modified page,
     * but only if the page has frontmatter with tags. Pages without frontmatter metadata
     * are not curated content and should not appear in Google News.
     *
     * @param out the PrintWriter
     * @param page the recently modified page
     * @param changed the page's content-changed instant, emitted as the publication date
     * @param pageManager the page manager for reading page text
     * @param publicationName the publication name (wiki application name)
     * @param dateFormat the date formatter for publication date
     */
    private void writeNewsEntryIfTagged( final PrintWriter out, final Page page, final Instant changed,
                                          final PageManager pageManager, final String publicationName,
                                          final DateTimeFormatter dateFormat ) {
        final String rawText = pageManager.getPureText( page );
        if ( rawText == null || rawText.isEmpty() ) {
            return;
        }

        final ParsedPage parsed = FrontmatterParser.parse( rawText );
        if ( parsed.metadata().isEmpty() ) {
            return;
        }

        // Extract tags for news:keywords
        String keywords = null;
        final Object tags = parsed.metadata().get( "tags" );
        if ( tags instanceof java.util.List< ? > tagList && !tagList.isEmpty() ) {
            keywords = tagList.stream()
                .map( Object::toString )
                .collect( java.util.stream.Collectors.joining( ", " ) );
        }

        final String pubDate = dateFormat.format( changed.atZone( ZoneOffset.UTC ).toLocalDate() );

        out.println( "    <news:news>" );
        out.println( "      <news:publication>" );
        out.println( "        <news:name>" + SitemapXml.escapeXml( publicationName ) + "</news:name>" );
        out.println( "        <news:language>en</news:language>" );
        out.println( "      </news:publication>" );
        out.println( "      <news:publication_date>" + pubDate + "</news:publication_date>" );
        final Object fmTitle = parsed.metadata().get( "title" );
        final String newsTitle = fmTitle != null && !fmTitle.toString().isBlank() ? fmTitle.toString().trim() : page.getName();
        out.println( "      <news:title>" + SitemapXml.escapeXml( newsTitle ) + "</news:title>" );
        if ( keywords != null ) {
            out.println( "      <news:keywords>" + SitemapXml.escapeXml( keywords ) + "</news:keywords>" );
        }
        out.println( "    </news:news>" );
    }

    /**
     * Checks if a page should be excluded from the sitemap.
     *
     * @param pageName the name of the page
     * @return true if the page should be excluded
     */
    private boolean isExcludedPage( final String pageName ) {
        if ( "Main".equals( pageName ) ) {
            return false;
        }
        return systemPageRegistry != null && systemPageRegistry.isSystemPage( pageName );
    }

    /**
     * Returns the underlying filesystem provider, unwrapping the caching layer.
     * <p>
     * The provider chain may be structured as:
     * {@code CachingProvider -> FileSystemProvider/VersioningFileProvider}
     * </p>
     * <p>
     * This method unwraps the one {@link CachingProvider} layer, if present, so that sitemap
     * generation reads directly from the storage provider rather than potentially stale cache data.
     * </p>
     *
     * @param pageManager the page manager to get the provider from
     * @return the underlying filesystem provider
     */
    private PageProvider getFilesystemProvider( final PageManager pageManager ) {
        PageProvider provider = pageManager.getProvider();

        // Unwrap CachingProvider if present
        if ( provider instanceof CachingProvider cachingProvider ) {
            provider = cachingProvider.getRealProvider();
        }

        LOG.debug( "Using filesystem provider: {}", provider.getClass().getName() );
        return provider;
    }

}
