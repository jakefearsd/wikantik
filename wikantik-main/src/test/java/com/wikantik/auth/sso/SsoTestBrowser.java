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

import com.wikantik.MockEngineBuilder;
import com.wikantik.api.core.Engine;
import com.wikantik.auth.WikiPrincipal;
import com.wikantik.auth.login.WebContainerCallbackHandler;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;

import javax.security.auth.Subject;
import javax.security.auth.login.LoginException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A browser at the wiki's single sign-on addresses. The two servlets and the login module are the real ones; there is
 * no engine behind them, so a sign-in rests on the assertion alone.
 */
final class SsoTestBrowser {

    static final String CONTEXT = "/wiki-app";

    private final Engine engine = MockEngineBuilder.engine().build();
    private final SSORedirectServlet login = new SSORedirectServlet();
    private final SSOCallbackServlet callback;
    /** Null until the first request that needs one, and replaced when the wiki renews it. */
    MockHttpSession session;
    /** The login name the last callback signed in, or null. */
    String signedInAs;

    SsoTestBrowser( final SSOConfig config, final Map< String, String > loginOptions ) {
        SSOConfigHolder.setConfig( engine, config );
        callback = new SSOCallbackServlet() {
            private static final long serialVersionUID = 1L;

            @Override
            void completeLogin( final HttpServletRequest request ) {
                signedInAs = signIn( request, loginOptions );
            }

            @Override
            String signedInLoginName( final HttpServletRequest request ) {
                return signedInAs;
            }
        };
        inject( login, SSORedirectServlet.class );
        inject( callback, SSOCallbackServlet.class );
    }

    void close() {
        SSOConfigHolder.removeConfig( engine );
    }

    private < S extends HttpServlet > void inject( final S servlet, final Class< S > type ) {
        try {
            final var field = type.getDeclaredField( "engine" );
            field.setAccessible( true );
            field.set( servlet, engine );
        } catch( final ReflectiveOperationException e ) {
            throw new IllegalStateException( e );
        }
    }

    private static String signIn( final HttpServletRequest request, final Map< String, String > options ) {
        final Subject subject = new Subject();
        final SSOLoginModule module = new SSOLoginModule();
        module.initialize( subject, new WebContainerCallbackHandler( null, request ), new HashMap<>(), options );
        try {
            return module.login() && module.commit()
                    ? subject.getPrincipals( WikiPrincipal.class ).iterator().next().getName() : null;
        } catch( final LoginException e ) {
            return null; // as DefaultAuthenticationManager does: the reader stays a guest
        }
    }

    MockHttpServletRequest request( final String method, final String path, final Map< String, String > parameters ) {
        final MockHttpServletRequest request = new MockHttpServletRequest( method, CONTEXT + path );
        request.setContextPath( CONTEXT );
        request.setServletPath( path );
        request.setParameters( parameters );
        if( "GET".equals( method ) && !parameters.isEmpty() ) {
            request.setQueryString( OidcTestProvider.encode( parameters ) );
        }
        if( session != null && !session.isInvalid() ) {
            request.setSession( session );
        }
        return request;
    }

    MockHttpServletResponse send( final HttpServlet servlet, final MockHttpServletRequest request ) {
        final MockHttpServletResponse response = new MockHttpServletResponse();
        try {
            servlet.service( request, response );
        } catch( final Exception e ) {
            throw new IllegalStateException( e );
        }
        session = ( MockHttpSession ) request.getSession( false );
        return response;
    }

    MockHttpServletResponse login( final Map< String, String > parameters ) {
        return send( login, request( "GET", "/sso/login", parameters ) );
    }

    /** Where "Sign out" sends this browser; the wiki's session is over then. */
    java.util.Optional< String > signOut() {
        final java.util.Optional< String > address = SsoSignOut.url( engine, request( "POST", "/api/auth/logout", Map.of() ) );
        session.invalidate();
        return address;
    }

    /** The staff provider sends the browser back after a sign-out. */
    MockHttpServletResponse staffSignedOut( final Map< String, String > parameters ) {
        final StaffSignedOutServlet servlet = new StaffSignedOutServlet();
        inject( servlet, StaffSignedOutServlet.class );
        return send( servlet, request( "GET", "/sso/staff/signed-out", parameters ) );
    }

    /** A provider's server calls, without a browser. */
    int backChannel( final String logoutToken ) {
        final MockHttpServletRequest call = new MockHttpServletRequest( "POST", CONTEXT + "/sso/backchannel" );
        call.setContent( ( "logout_token=" + logoutToken ).getBytes( StandardCharsets.UTF_8 ) );
        return send( new SsoBackChannelLogoutServlet( engine ), call ).getStatus();
    }

    MockHttpServletResponse staffLogin( final Map< String, String > parameters ) {
        return send( login, request( "GET", "/sso/staff/login", parameters ) );
    }

    MockHttpServletResponse staffCallback( final Map< String, String > parameters ) {
        signedInAs = null;
        return send( callback, request( "GET", "/sso/staff/callback", parameters ) );
    }

    MockHttpServletResponse login( final MockHttpServletRequest request ) {
        return send( login, request );
    }

    MockHttpServletResponse callback( final String method, final Map< String, String > parameters ) {
        signedInAs = null;
        return send( callback, request( method, "/sso/callback", parameters ) );
    }

    /** A GET whose address is not one a browser would make: names may come twice, as a container then reports them. */
    MockHttpServletResponse callback( final String query ) {
        signedInAs = null;
        final MockHttpServletRequest request = request( "GET", "/sso/callback", Map.of() );
        request.setQueryString( query );
        for( final String pair : query.split( "&" ) ) {
            final int eq = pair.indexOf( '=' );
            request.addParameter( URLDecoder.decode( pair.substring( 0, eq ), StandardCharsets.UTF_8 ),
                    URLDecoder.decode( pair.substring( eq + 1 ), StandardCharsets.UTF_8 ) );
        }
        return send( callback, request );
    }

    /** The parameters of an address, decoded, in their order. */
    static Map< String, String > query( final String address ) {
        final Map< String, String > found = new LinkedHashMap<>();
        for( final String pair : URI.create( address ).getRawQuery().split( "&" ) ) {
            final int eq = pair.indexOf( '=' );
            final String before = found.put( URLDecoder.decode( pair.substring( 0, eq ), StandardCharsets.UTF_8 ),
                    URLDecoder.decode( pair.substring( eq + 1 ), StandardCharsets.UTF_8 ) );
            if( before != null ) {
                throw new AssertionError( "sent twice: " + pair );
            }
        }
        return found;
    }
}
