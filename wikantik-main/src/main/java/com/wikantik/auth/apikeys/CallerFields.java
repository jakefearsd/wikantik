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
package com.wikantik.auth.apikeys;

import java.util.Map;
import java.util.TreeMap;

/**
 * The product-neutral {@code caller.*} log fields (SA-114): who a program's call came from, as its credential says.
 * The same four names in every Simple Agility product, so they are never renamed here alone.
 */
public final class CallerFields {

    private static final String KIND = "caller.kind";

    private CallerFields() {
    }

    /**
     * The fields for a call made with {@code key}; for null, a call let in with no credential, only
     * {@code caller.kind=none}. The id is the key's row id, never the token, its hash or a login.
     */
    public static Map< String, String > of( final ApiKeyService.Record key ) {
        final Map< String, String > fields = new TreeMap<>();
        if ( key == null ) {
            fields.put( KIND, "none" );
            return fields;
        }
        fields.put( KIND, key.isService() ? "service" : "agent" );
        fields.put( "caller.id", Integer.toString( key.id() ) );
        putUnlessBlank( fields, "caller.name", key.label() );
        putUnlessBlank( fields, "caller.owner", key.principalLogin() );
        return fields;
    }

    private static void putUnlessBlank( final Map< String, String > fields, final String name, final String value ) {
        if ( value != null && !value.isBlank() ) {
            fields.put( name, value );
        }
    }
}
