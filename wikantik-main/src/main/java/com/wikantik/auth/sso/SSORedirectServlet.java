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

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.api.core.Engine;
import com.wikantik.api.spi.Wiki;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;

/**
 * Servlet that initiates the SSO authentication flow by redirecting the user
 * to the configured Identity Provider.
 * <p>
 * This servlet is mapped to {@code /sso/login} and accepts an optional
 * {@code client_name} parameter to select the SSO client (e.g., "OidcClient"
 * or "SAML2Client"). If not specified, the first configured client is used. An optional {@code return}
 * parameter names the page to land on afterwards; it is kept only if {@link SsoReturnPath#sanitize} accepts it.
 * The servlet answers 404 when SSO is not enabled, and sends the user to {@code /login?error=...} when no client
 * can be found or the redirect cannot be built.
 * </p>
 *
 * @since 3.1
 */
public class SSORedirectServlet extends HttpServlet {

    private static final long serialVersionUID = 1L;

    private static final Logger LOG = LogManager.getLogger( SSORedirectServlet.class );

    private transient Engine engine;

    @Override
    public void init( final ServletConfig config ) throws ServletException {
        super.init( config );
        engine = Wiki.engine().find( config.getServletContext(), null );
    }

    @Override
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        final SSOConfig ssoConfig = SSOConfigHolder.getConfig( engine );
        if( ssoConfig == null || !ssoConfig.isEnabled() ) {
            response.sendError( HttpServletResponse.SC_NOT_FOUND, "SSO is not enabled." );
            return;
        }

        if( ssoConfig.clients() == null ) {
            response.sendError( HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "SSO configuration error." );
            return;
        }

        final boolean forStaff = StaffRealm.isAsked( request );
        if( forStaff && ssoConfig.staff().isEmpty() ) {
            response.sendError( HttpServletResponse.SC_NOT_FOUND, "There is no sign-in of its own for staff." );
            return;
        }

        final String from = StaffRealm.errorSuffix( request );
        final String clientName = forStaff ? "(staff)" : request.getParameter( SSOConfig.PARAM_CLIENT_NAME );
        try {
            final Optional< SsoClient > clientOpt = forStaff ? ssoConfig.staff().flatMap( StaffRealm::client ) : ssoConfig.clientFor( clientName );
            if( clientOpt.isEmpty() ) {
                LOG.error( "No SSO client found for name: {}", clientName );
                response.sendRedirect( request.getContextPath() + "/login?error=no_sso_client" + from );
                return;
            }

            final SsoClient client = clientOpt.get();
            if( client instanceof OidcSsoClient && !isReachable( ssoConfig, forStaff ) ) {
                LOG.warn( "Single sign-on is unavailable: the identity provider does not answer" );
                response.sendRedirect( request.getContextPath() + "/login?error=sso_unavailable" + from );
                return;
            }
            rememberReturnPath( request );
            LOG.debug( "Initiating SSO redirect with client: {}", client.name() );

            final Optional< String > location = client.start( request, response );
            if( location.isPresent() ) {
                response.sendRedirect( withAccountChooser( request, client, location.get() ) + maxAge( ssoConfig, request ) );
            } else {
                // The binding wants a page that posts itself, which the content security policy forbids.
                response.setStatus( HttpServletResponse.SC_OK );
            }
        } catch( final Exception e ) {
            LOG.error( "Failed to initiate SSO redirect", e );
            response.sendRedirect( request.getContextPath() + "/login?error=sso_redirect_failed" + from );
        }
    }

    private static boolean isReachable( final SSOConfig config, final boolean forStaff ) {
        return forStaff ? config.staff().orElseThrow().isReachable() : config.isOidcProviderReachable();
    }

    private static String maxAge( final SSOConfig config, final HttpServletRequest request ) {
        return StaffRealm.isAsked( request ) ? config.staff().orElseThrow().maxAge( request ) : "";
    }

    /**
     * After a refused sign-in the login page asks for the provider's account chooser ({@code ?prompt=select_account}):
     * otherwise a provider that still has a session signs the same person in again without a question. No other value
     * is passed on.
     */
    private static String withAccountChooser( final HttpServletRequest request, final SsoClient client, final String location ) {
        if( !( client instanceof OidcSsoClient ) || !"select_account".equals( request.getParameter( "prompt" ) ) ) {
            return location;
        }
        return location + ( location.indexOf( '?' ) < 0 ? "?" : "&" ) + "prompt=select_account";
    }

    /**
     * Stores the page the user started signing in from ({@code ?return=}) so the callback can land them back
     * on it; an absent or unsafe value clears any path left over from an abandoned earlier attempt.
     */
    private static void rememberReturnPath( final HttpServletRequest request ) {
        final String raw = request.getParameter( "return" );
        final var returnPath = SsoReturnPath.sanitize( raw, request.getContextPath() );
        if( returnPath.isPresent() ) {
            request.getSession().setAttribute( SsoReturnPath.SESSION_ATTRIBUTE, returnPath.get() );
            return;
        }
        if( raw != null && !raw.isBlank() ) {
            LOG.warn( "Ignoring unsafe SSO return path (length {}); the user will land on the front page", raw.length() );
        }
        final var session = request.getSession( false );
        if( session != null ) {
            session.removeAttribute( SsoReturnPath.SESSION_ATTRIBUTE );
        }
    }
}
