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
import com.wikantik.api.core.Session;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.permissions.WikiPermission;
import com.wikantik.auth.sso.SSOConfig;
import com.wikantik.auth.sso.SSOConfigHolder;
import com.wikantik.auth.subsystem.AuthSubsystemBridge;
import com.wikantik.util.TextUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.security.Principal;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/**
 * The read-only "who am I" views of {@link AuthResource}: {@code GET /api/auth/user} (full session descriptor with SSO
 * availability) and the compact {@code me|session|status} shape. Invariant: read-only, never writes an audit row
 * (silent permission check), and the caller's login name appears only in the caller's own response.
 * Logs under {@link AuthResource}'s logger name.
 */
final class SessionInfoView {

    private static final Logger LOG = LogManager.getLogger( AuthResource.class );

    private final AuthResource servlet;

    SessionInfoView( final AuthResource servlet ) {
        this.servlet = servlet;
    }

    /**
     * D24: returns a small JSON object describing the current session. Always 200.
     * For anonymous callers, {@code authenticated} is false, {@code login} is null,
     * and {@code roles} is an empty list.
     */
    void me( final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {
        final Engine engine = servlet.getEngine();
        final Session session = Wiki.session().find( engine, request );

        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "authenticated", session.isAuthenticated() );
        if ( session.isAuthenticated() ) {
            result.put( "login", session.getLoginPrincipal().getName() );
            result.put( "fullName", session.getUserPrincipal().getName() );
            result.put( "mustChangePassword",
                    PasswordChangeGate.mustChangePassword( engine, request,
                            session.getLoginPrincipal().getName() ) );
        } else {
            result.put( "login", null );
            result.put( "fullName", null );
        }
        final List< String > roles = Arrays.stream( session.getRoles() )
                .map( Principal::getName )
                .toList();
        result.put( "roles", roles );

        servlet.sendJson( response, result );
    }

    /**
     * Returns current user session information.
     */
    void user( final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {

        LOG.debug( "GET auth/user" );

        final Engine engine = servlet.getEngine();
        final Session session = Wiki.session().find( engine, request );

        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "authenticated", session.isAuthenticated() );

        if ( session.isAuthenticated() ) {
            result.put( "username", session.getUserPrincipal().getName() );
            result.put( "loginPrincipal", session.getLoginPrincipal().getName() );
            // The caller's own opaque uid. Clients compare it with the authorId on shared content
            // (comments, ...) to recognise "mine" without any login name being published.
            result.put( "userId", servlet.getSubsystems().auth().publicIdentity()
                    .userIdForLogin( session.getLoginPrincipal().getName() ).orElse( null ) );
            result.put( "mustChangePassword",
                    PasswordChangeGate.mustChangePassword( engine, request, session.getLoginPrincipal().getName() ) );
        } else {
            result.put( "username", "anonymous" );
            result.put( "loginPrincipal", session.getLoginPrincipal().getName() );
            result.put( "userId", null );
        }

        final List< String > roles = Arrays.stream( session.getRoles() )
                .map( Principal::getName )
                .toList();
        result.put( "roles", roles );

        // An administrator who signed in as a reader: the page offers the staff sign-in instead of the administration.
        result.put( "administrationWithheld",
                AuthSubsystemBridge.fromLegacyEngine( engine ).authorization().isWithheldAdministrator( session ) );

        // Silent check (isPermitted, never checkPermission) so polling this endpoint writes no
        // access.denied audit rows; drives the SPA's "Import from Obsidian" menu item.
        result.put( "canCreatePages", session.isAuthenticated()
                && AuthSubsystemBridge.fromLegacyEngine( engine ).authorization()
                        .isPermitted( session, WikiPermission.CREATE_PAGES ) );

        // Tell the SPA whether SSO is available and where to start it, so the
        // login UI can render a "Continue with <provider>" button (which is
        // also the account-creation path under auto-provisioning). Present for
        // anonymous callers too — that's exactly when the login UI needs it.
        result.put( "sso", ssoInfo( engine, request ) );

        servlet.sendJson( response, result );
    }

    /**
     * Builds the {@code sso} descriptor for the auth/user response: whether SSO
     * is enabled, the URL that starts the flow, and a human-friendly provider
     * label derived from the OIDC discovery URI (Google / Facebook / generic).
     */
    private Map< String, Object > ssoInfo( final Engine engine, final HttpServletRequest request ) {
        final Properties props = engine.getWikiProperties();
        final boolean enabled = TextUtil.getBooleanProperty( props, SSOConfig.PROP_SSO_ENABLED, false );
        final Map< String, Object > sso = new LinkedHashMap<>();
        sso.put( "enabled", enabled );
        if ( enabled ) {
            sso.put( "loginUrl", request.getContextPath() + "/sso/login" );
            sso.put( "providerLabel", ssoProviderLabel( props ) );
            final SSOConfig config = SSOConfigHolder.getConfig( engine );
            if ( config != null && config.hasStaffSignIn() ) {
                sso.put( "staffLoginUrl", request.getContextPath() + "/sso/staff/login" );
            }
        }
        return sso;
    }

    /**
     * Derives a display label for the SSO button from the configured OIDC
     * discovery URI, or from the provider a broker is told to send readers to. Falls back to a generic label for SAML or unknown OIDC
     * providers so the button always reads sensibly.
     */
    static String ssoProviderLabel( final Properties props ) {
        final String discovery = props.getProperty( SSOConfig.PROP_OIDC_DISCOVERY_URI, "" ).toLowerCase( Locale.ROOT );
        final String hint = props.getProperty( SSOConfig.PROP_OIDC_IDP_HINT, "" ).trim();
        if ( discovery.contains( "google" ) || "google".equalsIgnoreCase( hint ) ) {
            return "Google";
        }
        if ( discovery.contains( "facebook" ) ) {
            return "Facebook";
        }
        return "single sign-on";
    }
}
