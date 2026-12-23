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
package com.wikantik.boot;

import com.wikantik.observability.HaDrainServlet;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.context.SmartLifecycle;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.function.Supplier;

/**
 * When the process is asked to stop, asks the wiki to hand over first ({@link HaDrainServlet}): finish its writes and
 * release the lease, so the other slot takes over at once instead of waiting for the lease to expire. Whatever goes wrong
 * here is logged, and the stop continues.
 */
class DrainOnStop implements SmartLifecycle {

    private static final Logger LOG = LogManager.getLogger( DrainOnStop.class );
    private static final int MAX_LOGGED_BODY = 200;

    private final Supplier< URI > endpoint;
    private final Duration limit;
    private volatile boolean running;

    DrainOnStop( final Supplier< URI > endpoint, final Duration limit ) {
        this.endpoint = endpoint;
        this.limit = limit;
        if ( System.getProperty( HaDrainServlet.TOKEN_PROPERTY, "" ).isBlank() ) {
            final byte[] token = new byte[ 16 ];
            new SecureRandom().nextBytes( token );
            System.setProperty( HaDrainServlet.TOKEN_PROPERTY, HexFormat.of().formatHex( token ) );
        }
    }

    /** The highest phase starts last, after the connector, and stops first, while the connector still answers. */
    @Override
    public int getPhase() {
        return Integer.MAX_VALUE;
    }

    @Override
    public void start() {
        running = true;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public void stop() {
        running = false;
        try ( HttpClient client = HttpClient.newBuilder().version( HttpClient.Version.HTTP_1_1 ).connectTimeout( limit ).build() ) {
            final HttpRequest request = HttpRequest.newBuilder( endpoint.get() )
                    .timeout( limit )
                    .header( HaDrainServlet.TOKEN_HEADER, System.getProperty( HaDrainServlet.TOKEN_PROPERTY ) )
                    .POST( HttpRequest.BodyPublishers.noBody() )
                    .build();
            final HttpResponse< String > answer = client.send( request, HttpResponse.BodyHandlers.ofString() );
            final String body = answer.body();
            LOG.info( "Drain before the stop answered HTTP {} {}", answer.statusCode(),
                    body.length() > MAX_LOGGED_BODY ? body.substring( 0, MAX_LOGGED_BODY ) + "..." : body );
        } catch ( final InterruptedException e ) {
            Thread.currentThread().interrupt();
            LOG.warn( "Interrupted while waiting for the drain; stopping anyway" );
        } catch ( final IOException | RuntimeException e ) {
            LOG.warn( "The drain before the stop failed; stopping anyway: {}", e.toString() );
        }
    }
}
