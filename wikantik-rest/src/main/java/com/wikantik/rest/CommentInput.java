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

import com.google.gson.JsonObject;
import com.wikantik.api.comments.CommentThread;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.UUID;

/**
 * Request-side value parsing for {@link CommentThreadResource}. Stateless; each method returns
 * {@code null} (or the default) for bad input and leaves writing the HTTP error to the caller.
 */
final class CommentInput {

    private static final Logger LOG = LogManager.getLogger( CommentInput.class );

    private CommentInput() {
    }

    /**
     * The optional {@code agentAvailable} flag: absent or JSON null means {@code true}; anything but a
     * JSON boolean yields {@code null} (the caller answers 400).
     */
    static Boolean agentAvailable( final JsonObject body ) {
        if ( !body.has( "agentAvailable" ) || body.get( "agentAvailable" ).isJsonNull() ) {
            return Boolean.TRUE;
        }
        if ( body.get( "agentAvailable" ).isJsonPrimitive()
                && body.get( "agentAvailable" ).getAsJsonPrimitive().isBoolean() ) {
            return body.get( "agentAvailable" ).getAsBoolean();
        }
        return null;
    }

    /** The status filter if it names a real status, otherwise {@code "all"}. */
    static String normalizeStatus( final String raw ) {
        if ( CommentThread.OPEN.equals( raw ) || CommentThread.RESOLVED.equals( raw )
                || CommentThread.DISMISSED.equals( raw ) ) return raw;
        return "all";
    }

    /** The UUID, or {@code null} when {@code raw} is not one. */
    static UUID parseUuid( final String raw ) {
        try {
            return UUID.fromString( raw );
        } catch ( final IllegalArgumentException e ) {
            // Client-supplied id; the caller answers 400.
            LOG.debug( "Not a UUID '{}': {}", raw, e.getMessage() );
            return null;
        }
    }
}
