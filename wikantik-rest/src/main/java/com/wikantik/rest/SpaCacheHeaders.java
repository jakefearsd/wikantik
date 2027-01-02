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

import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.featured.FeaturedSelection;
import com.wikantik.featured.FeaturedWiringHelper;
import com.wikantik.page.subsystem.PageSubsystemBridge;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.InputStream;

/**
 * Caching headers and validators for the SPA shell response. The weak ETag of a server-rendered page is a pure
 * function of (shell build, design system switch, page version, mtime, viewer-allowed, tracker tag, SEO policy and,
 * for a per-viewer page, the anonymous audience), so a copy cached for one audience can never be confirmed for
 * another. Logs under the filter's logger name.
 */
final class SpaCacheHeaders {

    private static final Logger LOG = LogManager.getLogger( SpaRoutingFilter.class );

    private volatile String shellFingerprint;
    private final SpaEngineAccess access;

    SpaCacheHeaders( final SpaEngineAccess access ) {
        this.access = access;
    }

    /**
     * Set the caching headers for this response and short-circuit conditional requests.
     *
     * <p>Three cases, in this order: a per-viewer page for a signed-in caller is {@code private, no-store} (whatever
     * the caller may not view is omitted, so their body must never be replayed to anyone else via a 304 on the same
     * browser; anonymous visitors all see the same thing and stay revalidatable); any other page is
     * {@code private, no-cache} with a validator, so matching validators short-circuit to a 304 before any body read,
     * render or injection work; non-page routes get the plain no-cache headers.
     *
     * @return {@code true} when a 304 was sent and the response is complete
     */
    boolean applyCacheValidators( final HttpServletRequest req, final HttpServletResponse resp,
                                          final SpaViewAccess.ViewState view, final String trackerTag ) {
        final Page cacheablePage = view.cacheablePage();
        if ( view.viewerDependent() && !SpaViewAccess.isAnonymous( view.viewer() ) ) {
            resp.setHeader( "Cache-Control", "private, no-store" );
            return false;
        }
        if ( cacheablePage == null ) {
            setNoCacheHeaders( resp );
            return false;
        }
        // The SSR output for a page is a pure function of (shell build, page version, mtime, viewer-allowed, and —
        // for a per-viewer page — the anonymous audience); the underlying render cache is already shared across
        // users by content hash.
        final String trackerFp = trackerTag.isEmpty() ? "" : "-t" + Integer.toHexString( trackerTag.hashCode() );
        final long lm = cacheablePage.getLastModified() == null
                ? 0L : cacheablePage.getLastModified().getTime();
        final Engine policyEngine = access.resolveEngine();
        final String policyFp = policyEngine == null ? "" : access.seoPolicy( policyEngine ).noindexFingerprint();
        final String featuredFp = featuredFingerprint( policyEngine, cacheablePage );
        final String designFp = access.designSystem() ? "-ds" : "";
        final String etag = etagFor( shellFingerprint( req.getServletContext() ) + designFp + policyFp + trackerFp + featuredFp,
                Math.max( cacheablePage.getVersion(), 1 ), lm, view.viewAllowed(), view.viewerDependent() );
        resp.setHeader( "ETag", etag );
        resp.setHeader( "Cache-Control", "private, no-cache" );
        if ( etag.equals( req.getHeader( "If-None-Match" ) ) ) {
            resp.setStatus( HttpServletResponse.SC_NOT_MODIFIED );
            return true;
        }
        return false;
    }

    /** The selection fingerprint suffix for a page that embeds {@code [{FeaturedPages}]}, else empty. */
    private static String featuredFingerprint( final Engine eng, final Page page ) {
        if ( eng == null ) {
            return "";
        }
        try {
            final String text = PageSubsystemBridge.fromLegacyEngine( eng ).pages().getPureText( page.getName(), -1 );
            return featuredFingerprint( text, FeaturedWiringHelper.serviceOf( eng ) );
        } catch ( final RuntimeException e ) {
            LOG.warn( "SpaRoutingFilter: featured fingerprint failed for '{}', omitted from ETag: {}",
                    page.getName(), e.getMessage() );
            return "";
        }
    }

    /**
     * {@code "-f" + selection.fingerprint()} when {@code text} calls the FeaturedPages plugin and a selection
     * exists; empty otherwise, and on any failure of the selection (logged).
     */
    static String featuredFingerprint( final String text, final FeaturedSelection selection ) {
        if ( text == null || selection == null || !text.contains( "[{FeaturedPages" ) ) {
            return "";
        }
        try {
            return "-f" + selection.fingerprint();
        } catch ( final RuntimeException e ) {
            LOG.warn( "SpaRoutingFilter: featured selection fingerprint failed, omitted from ETag: {}", e.getMessage() );
            return "";
        }
    }

    /** The first six SHA-256 bytes of {@code html}, as 12 lower-case hex digits. */
    static String fingerprintOf( final byte[] html ) throws java.security.NoSuchAlgorithmException {
        final byte[] digest = java.security.MessageDigest.getInstance( "SHA-256" ).digest( html );
        return java.util.HexFormat.of().formatHex( digest, 0, 6 );
    }

    /** SHA-256-prefix fingerprint of the deployed index.html; stable per deployment. */
    private String shellFingerprint( final ServletContext ctx ) {
        String fp = shellFingerprint;
        if ( fp == null ) {
            try ( InputStream in = ctx != null ? ctx.getResourceAsStream( "/index.html" ) : null ) {
                if ( in == null ) {
                    return "0";
                }
                fp = fingerprintOf( in.readAllBytes() );
                shellFingerprint = fp;
            } catch ( final java.io.IOException | java.security.NoSuchAlgorithmException
                      | RuntimeException e ) {
                LOG.warn( "SpaRoutingFilter: shell fingerprint failed: {}", e.getMessage() );
                return "0";
            }
        }
        return fp;
    }

    /**
     * Weak ETag for a served /wiki/{page} document: shell build + page version + mtime.
     *
     * <p>A denied caller gets a different response body (the bare SPA shell with a 404)
     * than a permitted one, so the validator MUST distinguish them: otherwise a browser
     * that cached the permitted body would be handed a 304 for it after the user logs
     * out, re-serving restricted content from its own cache.
     *
     * @param viewAllowed whether the caller holds {@code view} on the page
     */
    static String etagFor( final String shellFp, final int version, final long lastModifiedMillis,
                            final boolean viewAllowed ) {
        return etagFor( shellFp, version, lastModifiedMillis, viewAllowed, false );
    }

    /**
     * As {@link #etagFor(String, int, long, boolean)}, for a page whose body differs per viewer when
     * {@code anonymousAudience} is set: only anonymous callers get a validator for such a page, and it is marked so that
     * no copy cached for one audience can be confirmed for another.
     */
    static String etagFor( final String shellFp, final int version, final long lastModifiedMillis,
                            final boolean viewAllowed, final boolean anonymousAudience ) {
        return "W/\"" + shellFp + '-' + version + '-' + lastModifiedMillis
                + ( viewAllowed ? "-v" : "-d" ) + ( anonymousAudience ? "-a" : "" ) + '"';
    }

    static void setNoCacheHeaders( final HttpServletResponse resp ) {
        resp.setHeader( "Cache-Control", "no-store" );
        resp.setHeader( "Pragma", "no-cache" );
        resp.setHeader( "Expires", "0" );
        resp.setHeader( "Vary", "*" );
    }
}
