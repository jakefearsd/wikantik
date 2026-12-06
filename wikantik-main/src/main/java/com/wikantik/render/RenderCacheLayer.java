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
package com.wikantik.render;

import com.wikantik.api.core.Context;
import com.wikantik.api.core.ContextEnum;
import com.wikantik.api.core.Page;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.ReferenceManager;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.cache.CachingManager;
import com.wikantik.event.WikiEvent;
import com.wikantik.event.WikiPageEvent;
import com.wikantik.parser.WikiDocument;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Collection;
import java.util.function.Supplier;

/**
 * The document-cache and HTML-cache bookkeeping of {@link DefaultRenderingManager}: which renders may use a cache, the
 * cache keys, and eviction when a page is saved or deleted.
 * <p>
 * Split out so the rendering manager is about rendering and this class is about when a cached render is allowed and
 * when it must go. Invariants: the document cache is keyed without a principal, so a viewer-sensitive render is never
 * stored (see {@link HtmlViewCache#isViewerSensitive}); server-fence drawings are never held here (the outermost
 * render splices them in); keys and eviction are exactly those the manager used before the split. It logs under the
 * manager's logger name.
 */
final class RenderCacheLayer {

    private static final Logger LOG = LogManager.getLogger( DefaultRenderingManager.class );

    private final CachingManager cachingManager;
    private final PageManager pageManager;
    /** Resolved on use: the reference manager is built after the rendering manager. */
    private final Supplier< ReferenceManager > referenceManager;

    RenderCacheLayer( final CachingManager cachingManager,
                      final PageManager pageManager,
                      final Supplier< ReferenceManager > referenceManager ) {
        this.cachingManager = cachingManager;
        this.pageManager = pageManager;
        this.referenceManager = referenceManager;
    }

    boolean useDocumentCache( final Context context ) {
        return cachingManager.enabled( CachingManager.CACHE_DOCUMENTS ) && isPageView( context );
    }

    boolean useHtmlCache( final Context context ) {
        return cachingManager.enabled( CachingManager.CACHE_HTML ) && isPageView( context );
    }

    private static boolean isPageView( final Context context ) {
        return ContextEnum.PAGE_VIEW.getRequestContext().equals( context.getRequestContext() );
    }

    /** Key of the HTML cache (and the embed-body cache): page, version, plugin-execution flag. */
    String htmlCacheId( final Context context ) {
        return context.getRealPage().getName() + DefaultRenderingManager.VERSION_DELIMITER +
               context.getRealPage().getVersion() + DefaultRenderingManager.VERSION_DELIMITER +
               context.getVariable( Context.VAR_EXECUTE_PLUGINS );
    }

    /** Key of the document cache: the HTML key plus the display-text suffix. */
    String documentCacheId( final Context context ) {
        return htmlCacheId( context ) + DisplayText.cacheKeySuffix( context );
    }

    /**
     * The outcome of looking a page view up in the HTML cache: the hash of the raw page data (null when the HTML cache
     * is not used for this render), the viewer locale it was looked up for, and the cached HTML (null on a miss).
     */
    record HtmlProbe( String rawHash, String locale, String cached ) {
    }

    /**
     * Looks the page view up in the HTML cache. The entry is validated against the page data BEFORE the
     * pre-translate filters (they may rewrite it), with live values expanded, so it is re-rendered exactly when a
     * displayed value changes; {@code validation} is only evaluated when the cache is used.
     */
    HtmlProbe probeHtml( final Context context, final Supplier< String > validation ) {
        final String rawHash = useHtmlCache( context ) ? WikiDocument.hashPageData( validation.get() ) : null;
        final String locale = rawHash != null ? HtmlViewCache.viewerLocale( context ) : null;
        final String cached = rawHash == null ? null : HtmlViewCache.lookup( cachingManager, htmlCacheId( context ), rawHash, locale );
        return new HtmlProbe( rawHash, locale, cached );
    }

    /** Stores a rendered page view found missing by {@code probe}; never a viewer-dependent or uncached render. */
    void storeHtml( final Context context, final HtmlProbe probe, final String html ) {
        if( probe.rawHash() != null && !HtmlViewCache.isViewerSensitive( context ) ) {
            HtmlViewCache.store( cachingManager, htmlCacheId( context ),
                    new DefaultRenderingManager.HtmlCacheEntry( html, probe.rawHash(), probe.locale() ) );
        }
    }

    /** The document cached under {@code pageid}, or null. The caller validates it against the page data. */
    WikiDocument cachedDocument( final String pageid ) {
        return cachingManager.get( CachingManager.CACHE_DOCUMENTS, pageid, () -> null );
    }

    /**
     * Stores a freshly parsed document, unless the render depended on the viewer (a plugin executed or a
     * session-dependent variable resolved): plugin output is baked into the parsed AST, so caching it would serve
     * one user's ACL-filtered view to another.
     */
    void storeDocument( final Context context, final String pageid, final WikiDocument doc ) {
        if( useDocumentCache( context ) && !HtmlViewCache.isViewerSensitive( context ) ) {
            cachingManager.put( CachingManager.CACHE_DOCUMENTS, pageid, doc );
        }
    }

    /** Reacts to a page event: a deletion evicts the page and its referrers, a post-save begin likewise when a cache is on. */
    void onPageEvent( final WikiEvent event ) {
        if( event instanceof WikiPageEvent pageEvent && pageEvent.getType() == WikiPageEvent.PAGE_DELETED
                && pageEvent.getPageName() != null ) {
            evictWithReferrers( pageEvent.getPageName() );
            return;
        }
        if( isPostSaveBeginWithCacheEnabled( event ) ) {
            final String pageName = ( ( WikiPageEvent ) event ).getPageName();
            // Evict the saved page itself (text changed, so hash check would catch it,
            // but explicit eviction is cleaner)
            evict( pageName );

            final Collection< String > referringPages = referenceManager.get().findReferrers( pageName );

            // Flush also those pages that refer to this page (if a nonexistent page
            // appears, we need to flush the HTML that refers to the now-existent page)
            for( final String page : referringPages ) {
                LOG.debug( "Flushing cache for referring page {}", page );
                evict( page );
            }
        }
    }

    boolean isPostSaveBeginWithCacheEnabled( final WikiEvent event ) {
        return event instanceof WikiPageEvent
               && event.getType() == WikiPageEvent.POST_SAVE_BEGIN
               && ( cachingManager.enabled( CachingManager.CACHE_DOCUMENTS ) || cachingManager.enabled( CachingManager.CACHE_HTML ) );
    }

    void evictWithReferrers( final String name ) {
        evict( name );
        final ReferenceManager refs = referenceManager.get();
        if( refs != null ) {
            for( final String referrer : refs.findReferrers( name ) ) {
                evict( referrer );
            }
        }
    }

    void evict( final String pageName ) {
        final Page page = pageManager.getPage( pageName );
        final int version = ( page != null ) ? page.getVersion() : PageProvider.LATEST_VERSION;
        HtmlViewCache.evictVersion( cachingManager, pageName, version );
        // Defensive: also try LATEST_VERSION sentinel in case cached under -1
        if ( version != PageProvider.LATEST_VERSION ) {
            HtmlViewCache.evictVersion( cachingManager, pageName, PageProvider.LATEST_VERSION );
        }
        LOG.debug( "Evicted render cache for {} (version={})", pageName, version );
    }
}
