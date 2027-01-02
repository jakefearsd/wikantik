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
package com.wikantik.auth.sso;

import com.nimbusds.jwt.JWTParser;
import com.wikantik.api.core.Engine;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.login.LoginTokens;
import com.wikantik.auth.login.ProviderSession;
import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.text.ParseException;
import java.util.Optional;

/**
 * {@code POST /sso/backchannel}: the OpenID Connect provider says that a session has ended there, for example because the
 * reader signed out of another product, and the sessions that came from it end here too (OpenID Connect Back-Channel
 * Logout 1.0).
 *
 * <p>The provider's server calls, not a browser: there is no cookie and no CSRF token, and the signed
 * {@code logout_token} is the whole credential ({@link LogoutTokens}). The answer is a bare status. The reason for a
 * refusal is in the log only.</p>
 */
public class SsoBackChannelLogoutServlet extends HttpServlet {

    private static final long serialVersionUID = 1L;

    private static final Logger LOG = LogManager.getLogger( SsoBackChannelLogoutServlet.class );

    /** The largest body read, in bytes; a logout token is about 1 KB. */
    static final int MAX_BODY = 16 * 1024;

    private static final String TOKEN_FIELD = "logout_token=";

    private transient Engine engine;

    /** For the servlet container. */
    public SsoBackChannelLogoutServlet() {
    }

    SsoBackChannelLogoutServlet( final Engine engine ) {
        this.engine = engine;
    }

    @Override
    public void init( final ServletConfig config ) throws ServletException {
        super.init( config );
        engine = Wiki.engine().find( config.getServletContext(), null );
    }

    @Override
    protected void service( final HttpServletRequest request, final HttpServletResponse response ) throws IOException {
        response.setHeader( "Cache-Control", "no-store" );
        final SSOConfig config = SSOConfigHolder.getConfig( engine );
        if( config == null || !config.isEnabled() || !config.hasOidcClient() && !config.hasStaffSignIn() ) {
            response.setStatus( HttpServletResponse.SC_NOT_FOUND );
            return;
        }
        if( !"POST".equals( request.getMethod() ) ) {
            response.setHeader( "Allow", "POST" );
            response.setStatus( HttpServletResponse.SC_METHOD_NOT_ALLOWED );
            return;
        }
        final Optional< ProviderSession > over = token( request )
                .flatMap( token -> config.logoutTokensOf( claimedIssuer( token ) ).flatMap( LogoutTokenSource::get )
                        .flatMap( tokens -> tokens.check( token ) ) );
        response.setStatus( over.isEmpty() ? HttpServletResponse.SC_BAD_REQUEST : end( config, over.get() ) );
    }

    private int end( final SSOConfig config, final ProviderSession over ) {
        try {
            final int count = config.sessions().end( over, LoginTokens.store( engine ) );
            LOG.info( "Signed out at the identity provider: {} browser session(s) ended here or lost their administration", count );
            return HttpServletResponse.SC_OK;
        } catch( final SQLException e ) {
            LOG.warn( "Signed out at the identity provider: the browser sessions ended, but the remember-me records could "
                    + "not be deleted and work until they expire: {}", e.getMessage(), e );
            return HttpServletResponse.SC_INTERNAL_SERVER_ERROR;
        }
    }

    /** Who the token says it is from, which only chooses whose keys it is checked with; empty when it does not say. */
    private static String claimedIssuer( final String token ) {
        try {
            final String issuer = JWTParser.parse( token ).getJWTClaimsSet().getIssuer();
            return issuer == null ? "" : issuer;
        } catch( final ParseException e ) {
            LOG.debug( "A sign-out call whose token cannot be read: {}", e.getMessage() );
            return "";
        }
    }

    /**
     * The token in the posted form; empty when there is none, or the body is too large. Read from the stream, because
     * {@code getParameter} would first take in as much as the container allows.
     */
    private static Optional< String > token( final HttpServletRequest request ) throws IOException {
        final byte[] body = request.getInputStream().readNBytes( MAX_BODY + 1 );
        if( body.length > MAX_BODY ) {
            LOG.debug( "Refused a sign-out call of more than {} bytes", MAX_BODY );
            return Optional.empty();
        }
        for( final String field : new String( body, StandardCharsets.UTF_8 ).split( "&" ) ) {
            if( field.startsWith( TOKEN_FIELD ) ) {
                try {
                    return Optional.of( URLDecoder.decode( field.substring( TOKEN_FIELD.length() ), StandardCharsets.UTF_8 ) );
                } catch( final IllegalArgumentException e ) {
                    LOG.debug( "Refused a sign-out call with a malformed form: {}", e.getMessage() );
                    return Optional.empty();
                }
            }
        }
        LOG.debug( "Refused a sign-out call without a logout token" );
        return Optional.empty();
    }
}
