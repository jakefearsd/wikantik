/*
 * Copyright 2025 The Apache Software Foundation.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.wikantik.http.filter;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;

import java.io.IOException;
import java.util.regex.Pattern;

/**
 * Sets {@code Cache-Control} headers for static assets and the SPA entry point.
 *
 * <ul>
 *   <li>{@code /assets/*} with a Vite content hash (a dash and eight base64url
 *       characters before the extension) receives {@code public, max-age=31536000, immutable} — safe because
 *       the hash changes whenever the file content changes. An error response for such a
 *       path gets {@code no-store} instead: a cached 404 would keep a chunk missing after
 *       it exists again, and a reload could never recover.</li>
 *   <li>{@code /index.html} receives {@code no-store} — prevents the browser from caching
 *       the entry point so it always fetches the latest asset references.</li>
 *   <li>All other paths pass through without a {@code Cache-Control} header.</li>
 * </ul>
 */
public class CacheHeaderFilter implements Filter {

    /**
     * Matches Vite's content-hashed filenames: a dash, eight base64url characters (which include
     * {@code -} and {@code _}), then the extension, e.g. {@code index-BCNdZRMf.js} or {@code index-BgKu-zJ-.js}.
     */
    private static final Pattern HASHED_ASSET = Pattern.compile( "-[A-Za-z0-9_-]{8}\\.[A-Za-z0-9]+$" );

    @Override
    public void init( final FilterConfig filterConfig ) throws ServletException {
    }

    @Override
    public void doFilter( final ServletRequest request, final ServletResponse response,
                           final FilterChain chain ) throws IOException, ServletException {
        final HttpServletRequest req = ( HttpServletRequest ) request;
        final HttpServletResponse resp = ( HttpServletResponse ) response;
        final String context = req.getContextPath();
        final String path = context == null ? req.getRequestURI() : req.getRequestURI().substring( context.length() );

        // setHeader (not addHeader) — for Cache-Control we must replace, not append,
        // to avoid conflicting directives from other components.
        if ( path.startsWith( "/assets/" ) && HASHED_ASSET.matcher( path ).find() ) {
            resp.setHeader( "Cache-Control", "public, max-age=31536000, immutable" );
            boolean completed = false;
            try {
                chain.doFilter( request, new UncachedErrorResponse( resp ) );
                completed = true;
            } finally {
                if ( !completed ) {
                    // The container answers an exception with a 500 on its own response, not through the wrapper.
                    resp.setHeader( "Cache-Control", "no-store" );
                }
            }
            return;
        } else if ( "/index.html".equals( path ) || "/".equals( path ) || path.isEmpty() ) {
            // The context root serves the SPA shell via the welcome-file, but the
            // request URI is "/" (or "" for a bare context), not "/index.html". Without
            // no-store here the browser caches the root shell and can serve a stale
            // bundle on a later full-page load — notably the SSO callback's redirect
            // landing — which then trips the "new version available" banner.
            resp.setHeader( "Cache-Control", "no-store" );
            resp.setHeader( "Pragma", "no-cache" );
            resp.setHeader( "Expires", "0" );
            resp.setHeader( "Vary", "*" );
        }

        chain.doFilter( request, response );
    }

    @Override
    public void destroy() {
    }

    /** Replaces the long-lived {@code Cache-Control} as soon as the response turns into an error. */
    private static final class UncachedErrorResponse extends HttpServletResponseWrapper {

        private UncachedErrorResponse( final HttpServletResponse response ) {
            super( response );
        }

        @Override
        public void sendError( final int status ) throws IOException {
            dropCachingOnError( status );
            super.sendError( status );
        }

        @Override
        public void sendError( final int status, final String message ) throws IOException {
            dropCachingOnError( status );
            super.sendError( status, message );
        }

        @Override
        public void setStatus( final int status ) {
            dropCachingOnError( status );
            super.setStatus( status );
        }

        private void dropCachingOnError( final int status ) {
            if ( status >= SC_BAD_REQUEST ) {
                setHeader( "Cache-Control", "no-store" );
            }
        }
    }
}
