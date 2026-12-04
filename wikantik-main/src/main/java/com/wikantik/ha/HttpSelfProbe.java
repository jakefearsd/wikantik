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
package com.wikantik.ha;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** Probes this container's own HTTP endpoint; healthy only on status 200. */
public final class HttpSelfProbe implements SelfProbe {

    private static final Logger LOG = LogManager.getLogger( HttpSelfProbe.class );

    private final HttpClient client;
    private final HttpRequest request;

    public HttpSelfProbe( final URI url, final Duration timeout ) {
        this.client = HttpClient.newBuilder().connectTimeout( timeout ).build();
        this.request = HttpRequest.newBuilder( url ).timeout( timeout ).GET().build();
    }

    @Override
    public boolean ok() {
        try {
            return client.send( request, HttpResponse.BodyHandlers.discarding() ).statusCode() == 200;
        } catch ( final IOException e ) {
            LOG.debug( "Self probe failed: {}", e.getMessage() );
            return false;
        } catch ( final InterruptedException e ) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
