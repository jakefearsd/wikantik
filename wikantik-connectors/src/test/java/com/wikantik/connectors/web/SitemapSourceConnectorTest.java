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
package com.wikantik.connectors.web;

import com.wikantik.api.connectors.SourceItem;
import com.wikantik.api.connectors.SyncBatch;
import com.wikantik.api.connectors.SyncCursor;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class SitemapSourceConnectorTest {

    private static FetchResult xml( String url, String body ) {
        return new FetchResult( 200, "application/xml", body.getBytes( StandardCharsets.UTF_8 ), url );
    }
    private static FetchResult html( String url, String body ) {
        return new FetchResult( 200, "text/html", body.getBytes( StandardCharsets.UTF_8 ), url );
    }
    private static String urlset( String... locs ) {
        StringBuilder sb = new StringBuilder( "<urlset>" );
        for ( String l : locs ) sb.append( "<url><loc>" ).append( l ).append( "</loc></url>" );
        return sb.append( "</urlset>" ).toString();
    }
    private static SitemapConfig cfg( int maxPages, boolean sameHost ) {
        return new SitemapConfig( List.of( "https://ex.com/sitemap.xml" ), maxPages, 0,
            "WikantikCrawler/1.0", true, sameHost );
    }
    private static Set<String> uris( SyncBatch b ) {
        Set<String> s = new HashSet<>();
        for ( SourceItem i : b.items() ) s.add( i.sourceUri() );
        return s;
    }

    @Test void emitsOneItemPerListedUrl() {
        PageFetcher f = url -> switch ( url ) {
            case "https://ex.com/robots.txt" -> new FetchResult( 404, null, new byte[0], url );
            case "https://ex.com/sitemap.xml" -> xml( url, urlset( "https://ex.com/a", "https://ex.com/b" ) );
            case "https://ex.com/a", "https://ex.com/b" -> html( url, "<p>page</p>" );
            default -> new FetchResult( 404, null, new byte[0], url );
        };
        SyncBatch b = new SitemapSourceConnector( "sm1", cfg( 100, true ), f, ms -> {} ).poll( null );
        assertEquals( Set.of( "https://ex.com/a", "https://ex.com/b" ), uris( b ) );
        assertTrue( b.complete() );
        assertTrue( b.items().stream().allMatch( i -> "text/html".equals( i.contentType() ) ) );
    }

    @Test void listingLongerThanMaxPagesIsIncomplete() {
        PageFetcher f = url -> switch ( url ) {
            case "https://ex.com/sitemap.xml" -> xml( url, urlset( "https://ex.com/a", "https://ex.com/b", "https://ex.com/c" ) );
            case "https://ex.com/a", "https://ex.com/b", "https://ex.com/c" -> html( url, "<p>page</p>" );
            default -> new FetchResult( 404, null, new byte[0], url );
        };
        SyncBatch b = new SitemapSourceConnector( "sm1", cfg( 2, true ), f, ms -> {} ).poll( null );
        assertEquals( 2, b.items().size() );
        assertFalse( b.complete(), "page c was cut off by max_pages, so it must not be tombstoned" );
    }

    @Test void listingOfExactlyMaxPagesIsComplete() {
        PageFetcher f = url -> switch ( url ) {
            case "https://ex.com/sitemap.xml" -> xml( url, urlset( "https://ex.com/a", "https://ex.com/b" ) );
            case "https://ex.com/a", "https://ex.com/b" -> html( url, "<p>page</p>" );
            default -> new FetchResult( 404, null, new byte[0], url );
        };
        SyncBatch b = new SitemapSourceConnector( "sm1", cfg( 2, true ), f, ms -> {} ).poll( null );
        assertEquals( 2, b.items().size() );
        assertTrue( b.complete() );
    }

    @Test void sameHostOnlyDoesNotFetchForeignSubSitemap() {
        // A hostile index pointing at a foreign-host sub-sitemap must NOT be fetched when same_host_only
        // (fetch-amplification / SSRF-egress defense) — the connector never issues a GET to victim.com.
        String index = "<sitemapindex><sitemap><loc>https://ex.com/sm-ok.xml</loc></sitemap>"
            + "<sitemap><loc>https://victim.com/sm-evil.xml</loc></sitemap></sitemapindex>";
        Set<String> fetched = new HashSet<>();
        PageFetcher f = url -> {
            fetched.add( url );
            return switch ( url ) {
                case "https://ex.com/sitemap.xml" -> xml( url, index );
                case "https://ex.com/sm-ok.xml" -> xml( url, urlset( "https://ex.com/a" ) );
                case "https://ex.com/a" -> html( url, "<p>p</p>" );
                default -> new FetchResult( 404, null, new byte[0], url );   // robots.txt etc.
            };
        };
        Set<String> u = uris( new SitemapSourceConnector( "sm1", cfg( 100, true ), f, ms -> {} ).poll( null ) );
        assertTrue( u.contains( "https://ex.com/a" ) );
        assertFalse( fetched.contains( "https://victim.com/sm-evil.xml" ),
            "foreign-host sub-sitemap must never be fetched under same_host_only" );
    }

    // If the sitemap itself can't be fetched (ANY non-2xx — a missing sitemap is not proof the site
    // is empty), the enumeration is untrustworthy → incomplete batch, no tombstone derivation.
    @Test void sitemapFetchFailureMakesBatchIncomplete() {
        PageFetcher f = url -> switch ( url ) {
            case "https://ex.com/robots.txt" -> new FetchResult( 404, null, new byte[0], url );
            case "https://ex.com/sitemap.xml" -> new FetchResult( 503, null, new byte[0], url );
            default -> new FetchResult( 404, null, new byte[0], url );
        };
        SyncBatch b = new SitemapSourceConnector( "sm1", cfg( 100, true ), f, ms -> {} ).poll( null );
        assertFalse( b.complete(), "sitemap fetch failure → untrusted enumeration" );
        assertNull( b.nextCursor(), "untrusted batch returns the input cursor verbatim" );
        assertTrue( b.items().isEmpty() );
    }

    // Every configured sitemap URL fails to fetch — not just one of several. The existing AND-reduced
    // `trusted` flag already covers this (any failure taints; multiple failures still taint), so this
    // pins that the "all unreachable" case the feed connector needed a dedicated fix for was already
    // correct here, including with multiple configured sitemap URLs.
    @Test void allSitemapUrlsUnreachableMakesBatchIncompleteWithInputCursor() {
        SitemapConfig cfg = new SitemapConfig(
            List.of( "https://ex.com/sitemap.xml", "https://ex.org/sitemap.xml" ), 100, 0,
            "WikantikCrawler/1.0", true, true );
        PageFetcher f = url -> switch ( url ) {
            case "https://ex.com/robots.txt", "https://ex.org/robots.txt" -> new FetchResult( 404, null, new byte[0], url );
            case "https://ex.com/sitemap.xml" -> new FetchResult( 503, null, new byte[0], url );
            case "https://ex.org/sitemap.xml" -> new FetchResult( 0, null, new byte[0], url );   // network error
            default -> new FetchResult( 404, null, new byte[0], url );
        };
        SyncCursor input = new SyncCursor( "resume-7" );
        SyncBatch b = new SitemapSourceConnector( "sm1", cfg, f, ms -> {} ).poll( input );
        assertFalse( b.complete() );
        assertSame( input, b.nextCursor(), "all-failed batch must carry the input cursor verbatim" );
        assertTrue( b.items().isEmpty() );
    }

    // A transient failure fetching a LISTED page: the sitemap still lists it, so it is not absent —
    // the batch must be incomplete so the missing item is not tombstoned.
    @Test void listedPageTransientFailureMakesBatchIncomplete() {
        PageFetcher f = url -> switch ( url ) {
            case "https://ex.com/robots.txt" -> new FetchResult( 404, null, new byte[0], url );
            case "https://ex.com/sitemap.xml" -> xml( url, urlset( "https://ex.com/a", "https://ex.com/b" ) );
            case "https://ex.com/a" -> html( url, "<p>a</p>" );
            case "https://ex.com/b" -> new FetchResult( 500, "text/html", new byte[0], url );
            default -> new FetchResult( 404, null, new byte[0], url );
        };
        SyncBatch b = new SitemapSourceConnector( "sm1", cfg( 100, true ), f, ms -> {} ).poll( null );
        assertFalse( b.complete() );
        assertEquals( Set.of( "https://ex.com/a" ), uris( b ), "fetched pages still delivered" );
    }

    // A listed page that 404s is authoritatively gone — does not taint the batch.
    @Test void listedPage404DoesNotTaintBatch() {
        PageFetcher f = url -> switch ( url ) {
            case "https://ex.com/robots.txt" -> new FetchResult( 404, null, new byte[0], url );
            case "https://ex.com/sitemap.xml" -> xml( url, urlset( "https://ex.com/a", "https://ex.com/b" ) );
            case "https://ex.com/a" -> html( url, "<p>a</p>" );
            default -> new FetchResult( 404, null, new byte[0], url );   // /b → 404
        };
        SyncBatch b = new SitemapSourceConnector( "sm1", cfg( 100, true ), f, ms -> {} ).poll( null );
        assertTrue( b.complete(), "404 on a listed page = authoritative absence, batch stays trusted" );
        assertEquals( Set.of( "https://ex.com/a" ), uris( b ) );
    }

    @Test void recursesSitemapIndexOneLevel() {
        String index = "<sitemapindex><sitemap><loc>https://ex.com/sm-a.xml</loc></sitemap>"
            + "<sitemap><loc>https://ex.com/sm-b.xml</loc></sitemap></sitemapindex>";
        PageFetcher f = url -> switch ( url ) {
            case "https://ex.com/robots.txt" -> new FetchResult( 404, null, new byte[0], url );
            case "https://ex.com/sitemap.xml" -> xml( url, index );
            case "https://ex.com/sm-a.xml" -> xml( url, urlset( "https://ex.com/a" ) );
            case "https://ex.com/sm-b.xml" -> xml( url, urlset( "https://ex.com/b" ) );
            case "https://ex.com/a", "https://ex.com/b" -> html( url, "<p>p</p>" );
            default -> new FetchResult( 404, null, new byte[0], url );
        };
        assertEquals( Set.of( "https://ex.com/a", "https://ex.com/b" ),
            uris( new SitemapSourceConnector( "sm1", cfg( 100, true ), f, ms -> {} ).poll( null ) ) );
    }

    @Test void sameHostOnlyDropsForeignLocs() {
        PageFetcher f = url -> switch ( url ) {
            case "https://ex.com/robots.txt", "https://other.com/robots.txt" -> new FetchResult( 404, null, new byte[0], url );
            case "https://ex.com/sitemap.xml" -> xml( url, urlset( "https://ex.com/a", "https://other.com/evil" ) );
            case "https://ex.com/a" -> html( url, "<p>p</p>" );
            default -> new FetchResult( 404, null, new byte[0], url );
        };
        Set<String> u = uris( new SitemapSourceConnector( "sm1", cfg( 100, true ), f, ms -> {} ).poll( null ) );
        assertTrue( u.contains( "https://ex.com/a" ) );
        assertFalse( u.contains( "https://other.com/evil" ), "foreign-host loc must be dropped when same_host_only" );
    }

    @Test void respectsMaxPages() {
        PageFetcher f = url -> switch ( url ) {
            case "https://ex.com/robots.txt" -> new FetchResult( 404, null, new byte[0], url );
            case "https://ex.com/sitemap.xml" -> xml( url, urlset( "https://ex.com/a", "https://ex.com/b", "https://ex.com/c" ) );
            default -> html( url, "<p>p</p>" );
        };
        assertTrue( new SitemapSourceConnector( "sm1", cfg( 2, true ), f, ms -> {} ).poll( null ).items().size() <= 2 );
    }

    @Test void skipsRobotsDisallowedAndNonHtml() {
        PageFetcher f = url -> switch ( url ) {
            case "https://ex.com/robots.txt" -> new FetchResult( 200, "text/plain",
                "User-agent: *\nDisallow: /a\n".getBytes( StandardCharsets.UTF_8 ), url );
            case "https://ex.com/sitemap.xml" -> xml( url, urlset( "https://ex.com/a", "https://ex.com/b", "https://ex.com/img" ) );
            case "https://ex.com/b" -> html( url, "<p>b</p>" );
            case "https://ex.com/img" -> new FetchResult( 200, "image/png", new byte[]{1}, url );
            default -> new FetchResult( 404, null, new byte[0], url );
        };
        Set<String> u = uris( new SitemapSourceConnector( "sm1", cfg( 100, true ), f, ms -> {} ).poll( null ) );
        assertEquals( Set.of( "https://ex.com/b" ), u );   // /a robots-disallowed, /img non-html
    }
}
