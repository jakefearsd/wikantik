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

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.frontmatter.FrontmatterParseException;
import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.api.managers.PageManager;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Collection;

/**
 * {@code GET /admin/frontmatter-issues} — admin-only audit listing of pages whose
 * YAML frontmatter fails strict parsing. Use this to find and fix existing dirty
 * pages before relying on {@code FrontmatterValidationPageFilter} (default-enabled
 * via {@code wikantik.frontmatter.enforcement.enabled=true}) to reject every
 * subsequent save of those pages.
 *
 * <p>Typical workflow when adopting the validator on an existing wiki:</p>
 * <ol>
 *   <li>{@code GET /admin/frontmatter-issues} → list of broken pages with the
 *       SnakeYAML message and best-effort line/column.</li>
 *   <li>Fix each page in the editor or via the MCP {@code update_page} tool — the
 *       MCP path also auto-normalizes via {@code FrontmatterNormalizer}, so a fix
 *       may be as simple as re-saving with quoted values.</li>
 *   <li>Re-run the audit; once the list is empty, the validator is fully consistent
 *       with the corpus.</li>
 * </ol>
 *
 * <p>Scan cost is O(N) page reads, executed synchronously on the request thread.
 * Calling this on a large wiki should be infrequent — it's a migration tool, not
 * a dashboard polling target.</p>
 */
@RestController
@RequestMapping( "/admin/frontmatter-issues" )
public class AdminFrontmatterIssuesResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( AdminFrontmatterIssuesResource.class );

    public AdminFrontmatterIssuesResource( final Engine engine ) {
        super( engine );
    }

    /**
     * The scan's JSON body, memoised against the page-store version ({@link PageStoreVersion}) for at most
     * {@code wikantik.admin.scanCacheTTL} seconds: the audit parses the YAML of every page, and a result from before
     * a save, delete or rename is never served. A failed enumeration is not cached.
     */
    private final ScanCache< String > issuesCache = new ScanCache<>();

    /** Test seam: how many full scans have run. */
    final java.util.concurrent.atomic.AtomicInteger scans = new java.util.concurrent.atomic.AtomicInteger();

    @GetMapping
    protected void doGet( final HttpServletRequest req, final HttpServletResponse resp ) throws IOException {
        final PageManager pm = getSubsystems().page().pages();
        if ( pm == null ) {
            resp.setStatus( 503 );
            resp.setContentType( "application/json; charset=UTF-8" );
            resp.getWriter().write( "{\"error\":\"page manager unavailable\"}" );
            return;
        }

        final long version = PageStoreVersion.of( pm );
        final String body;
        try {
            body = issuesCache.get( ScanCache.ttlSeconds( getEngine() ), version, () -> scan( pm ) ).value();
        } catch ( final ScanFailed e ) {
            LOG.error( "frontmatter audit: getAllPages failed: {}", e.getCause().getMessage(), e.getCause() );
            resp.setStatus( 500 );
            resp.setContentType( "application/json; charset=UTF-8" );
            resp.getWriter().write( RestJson.errorBody( "page enumeration failed; see server log" ) );
            return;
        }
        resp.setContentType( "application/json; charset=UTF-8" );
        resp.setStatus( 200 );
        resp.getWriter().write( body );
    }

    /** The page listing could not be read. */
    private static final class ScanFailed extends RuntimeException {
        private static final long serialVersionUID = 1L;
        ScanFailed( final ProviderException cause ) {
            super( cause );
        }
    }

    /** One full scan; the serialised response envelope. */
    private String scan( final PageManager pm ) {
        scans.incrementAndGet();
        final JsonArray issues = new JsonArray();
        final Collection< Page > allPages;
        try {
            allPages = pm.getAllPages();
        } catch ( final ProviderException e ) {
            throw new ScanFailed( e );
        }
        int scanned = 0;
        int errors = 0;
        for ( final Page page : allPages ) {
            scanned++;
            final String name = page.getName();
            final String text;
            try {
                text = pm.getPureText( page );
            } catch ( final RuntimeException e ) {
                // A page that can't even be read is an issue worth surfacing —
                // the operator wanted to know about broken pages and this counts.
                LOG.warn( "frontmatter audit: failed to read '{}': {}", name, e.getMessage() );
                final JsonObject issue = new JsonObject();
                issue.addProperty( "pageName", name );
                issue.addProperty( "error", "page read failed: " + e.getMessage() );
                issues.add( issue );
                errors++;
                continue;
            }
            if ( text == null || text.isEmpty() ) {
                continue;
            }
            if ( !text.startsWith( "---\n" ) && !text.startsWith( "---\r\n" ) ) {
                // No frontmatter block — nothing to validate.
                continue;
            }
            try {
                FrontmatterParser.parseStrict( text );
            } catch ( final FrontmatterParseException fpe ) {
                final JsonObject issue = new JsonObject();
                issue.addProperty( "pageName", name );
                issue.addProperty( "error", fpe.getMessage() );
                if ( fpe.line() > 0 ) {
                    issue.addProperty( "line", fpe.line() );
                }
                if ( fpe.column() > 0 ) {
                    issue.addProperty( "column", fpe.column() );
                }
                issues.add( issue );
                errors++;
            }
        }

        final JsonObject data = new JsonObject();
        data.add( "issues", issues );
        data.addProperty( "issue_count", issues.size() );
        data.addProperty( "scanned", scanned );
        data.addProperty( "error_count", errors );

        final JsonObject envelope = new JsonObject();
        envelope.add( "data", data );
        return GSON.toJson( envelope );
    }
}
