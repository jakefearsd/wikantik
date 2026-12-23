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

import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.HttpSessionBindingEvent;
import jakarta.servlet.http.HttpSessionBindingListener;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The browser sessions that hold an {@link SsoAssertion}. A sign-out message at the callback address may come from the
 * provider itself or through any browser, and then the assertion it is about is in another session than the request's.
 * That session loses the assertion only: ending it is the work of {@link SsoSessions}.
 */
final class SsoAssertions {

    private static final Logger LOG = LogManager.getLogger( SsoAssertions.class );

    private static final String ATTRIBUTE = "sso.assertion.holder";

    private final Set< Holder > live = ConcurrentHashMap.newKeySet();

    /** Puts the assertion into the session, in place of an earlier one. */
    void keep( final HttpSession session, final SsoAssertion assertion ) {
        session.setAttribute( SsoAssertion.SESSION_ATTRIBUTE, assertion );
        session.setAttribute( ATTRIBUTE, new Holder( live, assertion.sessionId() ) );
    }

    /** Takes the assertions of this session at the provider out of every browser session. */
    void forget( final String providerSession ) {
        live.stream().filter( holder -> providerSession.equals( holder.providerSession ) ).forEach( Holder::forget );
    }

    /**
     * Stands beside the assertion. The container tells it when it enters and leaves a session, so expiry, a sign-out and
     * the copy into a renewed session keep the set right. It is not serializable on purpose, as in {@link SsoSessions}.
     */
    private static final class Holder implements HttpSessionBindingListener {

        private final Set< Holder > live;
        private final String providerSession;
        private volatile HttpSession session;

        Holder( final Set< Holder > live, final String providerSession ) {
            this.live = live;
            this.providerSession = providerSession;
        }

        @Override
        public void valueBound( final HttpSessionBindingEvent event ) {
            session = event.getSession();
            live.add( this );
        }

        @Override
        public void valueUnbound( final HttpSessionBindingEvent event ) {
            // When a session is renewed, the new one may take the attribute before the old one lets go of it.
            if( event.getSession() == session ) {
                live.remove( this );
            }
        }

        void forget() {
            try {
                SsoAssertion.forget( session );
                session.removeAttribute( ATTRIBUTE );
            } catch( final IllegalStateException e ) {
                LOG.debug( "A session that was to lose its assertion was over already: {}", e.getMessage() );
            }
        }
    }
}
