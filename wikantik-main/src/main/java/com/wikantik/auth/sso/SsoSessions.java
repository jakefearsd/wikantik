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

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.JWTParser;
import com.wikantik.auth.login.LoginTokenStore;
import com.wikantik.auth.login.ProviderSession;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.HttpSessionBindingEvent;
import jakarta.servlet.http.HttpSessionBindingListener;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.pac4j.core.util.Pac4jConstants;

import java.sql.SQLException;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The live browser sessions that came from an OpenID Connect provider, so that a sign-out there ends them here.
 *
 * <p>In memory, as the sessions themselves are: the proxy sends every request to one active instance. What outlives an
 * instance is the remember-me record, and that carries its provider session in the database.</p>
 *
 * <p><b>Order matters.</b> {@link #end} remembers the sign-out first and looks for sessions last; {@link #bind} adds the
 * session first and looks for a sign-out last. Whichever comes first, one of the two sees the other.</p>
 */
public final class SsoSessions {

    private static final Logger LOG = LogManager.getLogger( SsoSessions.class );

    /** The session attribute that ties a browser session to its provider session. */
    static final String ATTRIBUTE = "sso.providerSession";

    /** The request attribute holding the provider session of the sign-in this request completes. */
    static final String SIGN_IN = "sso.signIn";

    /** How many sign-outs are remembered, for how long, in case one overtakes the sign-in it ends. */
    static final int REMEMBERED = 1000;
    private static final Duration MEMORY = Duration.ofMinutes( 1 );

    private record Ended( ProviderSession session, Instant at ) { }

    private final Clock clock;
    private final Set< Binding > live = ConcurrentHashMap.newKeySet();
    private final Deque< Ended > ended = new ArrayDeque<>();

    SsoSessions( final Clock clock ) {
        this.clock = clock;
    }

    /**
     * Ties the browser session to the provider session it came from.
     *
     * @param session the browser session; null when it is over
     * @return false when either session has ended already: the caller must not sign the person in
     */
    public boolean bind( final HttpSession session, final ProviderSession from ) {
        if( session == null ) {
            return false;
        }
        try {
            session.setAttribute( ATTRIBUTE, new Binding( this, from ) );
        } catch( final IllegalStateException e ) {
            LOG.debug( "The browser session ended while the person signed in: {}", e.getMessage() );
            return false;
        }
        return !hasEnded( from );
    }

    /**
     * Ties the session of a sign-in that pac4j has just completed. A SAML one is tied to nothing, also when the browser
     * was signed in through an OIDC provider before.
     *
     * @return false when the provider has ended it already. The profile is dropped then, or the next request would sign
     *         in with it
     */
    public boolean bindSignIn( final HttpServletRequest request ) {
        final Optional< ProviderSession > from = SsoSignOut.idToken( request ).flatMap( SsoSessions::read );
        if( from.isEmpty() ) {
            forget( request );
            return true;
        }
        request.setAttribute( SIGN_IN, from.get() );
        if( bind( request.getSession( false ), from.get() ) ) {
            return true;
        }
        refuse( request );
        return false;
    }

    /**
     * Ties a session restored from a remember-me record that came from {@code from}.
     *
     * @return false when the provider has ended that one already
     */
    public boolean bindRestored( final HttpServletRequest request, final ProviderSession from ) {
        if( bind( request.getSession(), from ) ) {
            return true;
        }
        refuse( request );
        return false;
    }

    /**
     * True when the sign-in that this request completes has ended at the provider since. The browser session cannot tell:
     * the sign-out may have ended it already.
     */
    boolean signInEnded( final HttpServletRequest request ) {
        return request.getAttribute( SIGN_IN ) instanceof ProviderSession from && hasEnded( from );
    }

    private static void refuse( final HttpServletRequest request ) {
        forget( request );
        final HttpSession session = request.getSession( false );
        if( session != null ) {
            session.removeAttribute( Pac4jConstants.USER_PROFILES );
        }
    }

    /** Reads an ID token that pac4j has checked. */
    private static Optional< ProviderSession > read( final String idToken ) {
        try {
            final JWTClaimsSet claims = JWTParser.parse( idToken ).getJWTClaimsSet();
            if( claims.getIssuer() == null || claims.getSubject() == null ) {
                LOG.warn( "An ID token without issuer or subject: a sign-out at the identity provider will not end this session" );
                return Optional.empty();
            }
            return Optional.of( new ProviderSession( claims.getIssuer(), claims.getStringClaim( "sid" ), claims.getSubject(),
                    claims.getIssueTime() == null ? Instant.now() : claims.getIssueTime().toInstant() ) );
        } catch( final ParseException e ) {
            LOG.warn( "An ID token that cannot be read: a sign-out at the identity provider will not end this session: {}", e.getMessage() );
            return Optional.empty();
        }
    }

    /** True when a sign-out of the last minute names this session. */
    public boolean hasEnded( final ProviderSession from ) {
        final Instant oldest = clock.instant().minus( MEMORY );
        synchronized( ended ) {
            return ended.stream().anyMatch( e -> !e.at().isBefore( oldest ) && names( e.session(), from )
                    // One that names only the person means the sessions they had then, not the next sign-in.
                    && ( e.session().sid() != null || !from.issuedAt().isAfter( e.session().issuedAt() ) ) );
        }
    }

    /**
     * Ends the browser sessions that came from {@code over}, or from any session of its person when it names none, and
     * deletes their remember-me records.
     *
     * @param records the remember-me records; null when there are none
     * @return how many browser sessions were ended
     * @throws SQLException when the records could not be deleted; the browser sessions have ended all the same
     */
    int end( final ProviderSession over, final LoginTokenStore records ) throws SQLException {
        synchronized( ended ) {
            ended.addLast( new Ended( over, clock.instant() ) );
            if( ended.size() > REMEMBERED ) {
                ended.removeFirst();
            }
        }
        SQLException failure = null;
        try {
            if( records != null ) {
                records.deleteFor( over );
            }
        } catch( final SQLException e ) {
            failure = e; // thrown below: a database that is down must not keep anybody signed in
        } catch( final RuntimeException e ) {
            failure = new SQLException( e );
        }
        final int count = endLive( over );
        if( failure != null ) {
            throw failure;
        }
        return count;
    }

    private int endLive( final ProviderSession over ) {
        int count = 0;
        for( final Binding binding : live ) {
            if( names( over, binding.from ) && live.remove( binding ) ) {
                count += binding.endSession() ? 1 : 0;
            }
        }
        return count;
    }

    /** The provider session this browser signed in through; empty for any other sign-in. */
    static Optional< ProviderSession > of( final HttpServletRequest request ) {
        final HttpSession session = request.getSession( false );
        return session != null && session.getAttribute( ATTRIBUTE ) instanceof Binding binding
                ? Optional.of( binding.from ) : Optional.empty();
    }

    /** Unties the browser session, because another kind of sign-in took it over: the provider may no longer end it. */
    public static void forget( final HttpServletRequest request ) {
        final HttpSession session = request.getSession( false );
        if( session != null ) {
            session.removeAttribute( ATTRIBUTE );
        }
    }

    private static boolean names( final ProviderSession over, final ProviderSession from ) {
        return over.issuer().equals( from.issuer() ) && ( over.sid() != null ? over.sid().equals( from.sid() )
                : over.subject().equals( from.subject() ) );
    }

    /**
     * The attribute itself. The container tells it when it enters and leaves a session, so expiry, sign-out and pac4j's
     * copy into a renewed session keep the index right without further code. It is not serializable on purpose: a
     * container that stores its sessions leaves it out, and the login that follows ties the session again.
     */
    private static final class Binding implements HttpSessionBindingListener {

        private final SsoSessions owner;
        private final ProviderSession from;
        private volatile HttpSession session;

        Binding( final SsoSessions owner, final ProviderSession from ) {
            this.owner = owner;
            this.from = from;
        }

        @Override
        public void valueBound( final HttpSessionBindingEvent event ) {
            session = event.getSession();
            owner.live.add( this );
        }

        @Override
        public void valueUnbound( final HttpSessionBindingEvent event ) {
            // When a session is renewed, the new one may take the attribute before the old one lets go of it.
            if( event.getSession() == session ) {
                owner.live.remove( this );
            }
        }

        boolean endSession() {
            try {
                session.invalidate();
                return true;
            } catch( final IllegalStateException e ) {
                LOG.debug( "A session to be ended by the identity provider was over already: {}", e.getMessage() );
                return false;
            }
        }
    }
}
