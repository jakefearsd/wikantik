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
package com.wikantik.tomcat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import org.apache.catalina.Lifecycle;
import org.apache.catalina.LifecycleEvent;
import org.apache.catalina.LifecycleListener;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;

/**
 * Server-level Tomcat listener that makes SIGTERM drain the active container first.
 *
 * <p>On {@link Lifecycle#BEFORE_INIT_EVENT} it makes sure the JVM system property
 * {@code wikantik.ha.drainToken} holds a secret (random, 32 hex chars, unless an operator already set one);
 * the webapp reads it at request time. On {@link Lifecycle#BEFORE_STOP_EVENT} - fired by the Server before
 * any Service or Connector is stopped, so the HTTP connector still accepts requests - it POSTs to the
 * drain endpoint with that token and blocks until the webapp answers or the timeout passes.
 *
 * <p>It never throws and never logs the token: any failure is a WARN and shutdown carries on. The
 * default timeout of 25 seconds keeps the drain inside compose's {@code stop_grace_period: 30s}.
 */
public final class HaDrainListener implements LifecycleListener {

    private static final Log LOG = LogFactory.getLog( HaDrainListener.class );
    private static final String TOKEN_PROPERTY = "wikantik.ha.drainToken";
    private static final int MAX_LOGGED_BODY = 200;
    private static final String TOKEN_HEADER = "X-Wikantik-Drain-Token";

    // The two properties below are bean properties: Tomcat sets them from the {@code <Listener>} element's
    // attributes in server.xml, by name (drainUrl, timeoutSeconds), before the first lifecycle event.

    /** Where the drain POST goes; the connector must be reachable on this address while the Server is stopping. */
    private String drainUrl = "http://127.0.0.1:8080/api/health/drain";

    /** How long to wait for the connect and for the answer, each; values below 1 are treated as 1 when draining. */
    private int timeoutSeconds = 25;

    public String getDrainUrl() {
        return drainUrl;
    }

    public void setDrainUrl( final String drainUrl ) {
        this.drainUrl = drainUrl;
    }

    public int getTimeoutSeconds() {
        return timeoutSeconds;
    }

    public void setTimeoutSeconds( final int timeoutSeconds ) {
        this.timeoutSeconds = timeoutSeconds;
    }

    @Override
    public void lifecycleEvent( final LifecycleEvent event ) {
        try {
            if ( Lifecycle.BEFORE_INIT_EVENT.equals( event.getType() ) ) {
                ensureToken();
            } else if ( Lifecycle.BEFORE_STOP_EVENT.equals( event.getType() ) ) {
                drain();
            }
        } catch ( final Throwable t ) { // NOPMD - a listener must never break Tomcat's start or stop
            LOG.warn( "HaDrainListener: " + event.getType() + " handling failed; carrying on: " + t );
        }
    }

    private static synchronized void ensureToken() {
        final String existing = System.getProperty( TOKEN_PROPERTY );
        if ( existing != null && !existing.isBlank() ) {
            return;
        }
        final byte[] bytes = new byte[ 16 ];
        new SecureRandom().nextBytes( bytes );
        System.setProperty( TOKEN_PROPERTY, HexFormat.of().formatHex( bytes ) );
    }

    private void drain() {
        final String token = System.getProperty( TOKEN_PROPERTY );
        if ( token == null || token.isBlank() ) {
            LOG.warn( "HaDrainListener: no drain token is set; skipping the drain" );
            return;
        }
        if ( timeoutSeconds < 1 ) {
            LOG.warn( "HaDrainListener: timeoutSeconds=" + timeoutSeconds + " is not positive; using 1" );
        }
        final Duration timeout = Duration.ofSeconds( Math.max( 1, timeoutSeconds ) );
        try ( HttpClient client = HttpClient.newBuilder()
                .version( HttpClient.Version.HTTP_1_1 ).connectTimeout( timeout ).build() ) {
            final HttpRequest request = HttpRequest.newBuilder( URI.create( drainUrl ) )
                    .timeout( timeout )
                    .header( TOKEN_HEADER, token )
                    .POST( HttpRequest.BodyPublishers.noBody() )
                    .build();
            final HttpResponse< String > response = client.send( request, HttpResponse.BodyHandlers.ofString() );
            final String body = response.body();
            final String shown = body.length() > MAX_LOGGED_BODY ? body.substring( 0, MAX_LOGGED_BODY ) + "..." : body;
            LOG.info( "HaDrainListener: drain answered HTTP " + response.statusCode() + " " + shown );
        } catch ( final InterruptedException e ) {
            Thread.currentThread().interrupt();
            LOG.warn( "HaDrainListener: interrupted while waiting for the drain; carrying on" );
        } catch ( final Exception e ) {
            LOG.warn( "HaDrainListener: drain request to " + drainUrl + " failed; carrying on: " + e );
        }
    }
}
