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
package com.wikantik.auth;

import jakarta.servlet.http.HttpSession;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * How a log line names a browser session. Its id is as good as its cookie, so whoever could read it in a log could take the
 * session over. The tag is the start of the id's SHA-256: the same in every line about one session, and no way back to it.
 */
public final class SessionTag {

    private static final int BYTES = 4;
    private static final String NONE = "(none)";

    private SessionTag() {
    }

    /** @param session null for none */
    public static String of( final HttpSession session ) {
        return session == null ? NONE : ofId( session.getId() );
    }

    /** @param id null for none */
    public static String ofId( final String id ) {
        if ( id == null ) {
            return NONE;
        }
        try {
            final byte[] digest = MessageDigest.getInstance( "SHA-256" ).digest( id.getBytes( StandardCharsets.UTF_8 ) );
            return HexFormat.of().formatHex( digest, 0, BYTES );
        } catch ( final NoSuchAlgorithmException e ) {
            throw new IllegalStateException( "every Java runtime has SHA-256", e );
        }
    }
}
