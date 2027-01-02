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

import com.wikantik.auth.apikeys.ApiKeyService;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** A key's record, or a calling program's, as {@link AdminApiKeysResource} shows it. */
final class ApiKeyRows {

    private ApiKeyRows() {
    }

    /** Converts a Record to the API shape. The key_hash is exposed as a short fingerprint only. */
    static Map< String, Object > toJson( final ApiKeyService.Record r ) {
        final Map< String, Object > m = new LinkedHashMap<>();
        m.put( "id", r.id() );
        m.put( "principalLogin", r.principalLogin() );
        m.put( "label", r.label() );
        m.put( "scope", r.scope().wire() );
        m.put( "legacyScope", r.legacyScope() );
        m.put( "fingerprint", fingerprint( r.keyHash() ) );
        m.put( "createdAt", toIso( r.createdAt() ) );
        m.put( "createdBy", r.createdBy() );
        m.put( "lastUsedAt", toIso( r.lastUsedAt() ) );
        m.put( "revokedAt", toIso( r.revokedAt() ) );
        m.put( "revokedBy", r.revokedBy() );
        m.put( "active", r.isActive() );
        m.put( "kind", r.isService() ? "service" : "key" );
        if ( r.isService() ) {
            m.put( "issuer", r.service().identity().issuer() );
            m.put( "subject", r.service().identity().subject() );
            m.put( "pageType", r.service().pageType() );
        }
        return m;
    }

    private static String fingerprint( final String hash ) {
        return hash != null && hash.length() >= 12 ? hash.substring( 0, 12 ) : hash;
    }

    private static String toIso( final Instant i ) {
        return i != null ? i.toString() : null;
    }
}
