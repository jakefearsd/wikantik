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
import com.wikantik.api.frontmatter.ParsedPage;

import java.util.LinkedHashMap;
import java.util.Map;

/** Validation and merging of the {@code metadata} object in a page PUT or PATCH body. */
final class PageMetadataInput {

    private PageMetadataInput() {
    }

    /** Why the body's {@code metadata} is unusable (not an object, or a null value), or null when absent or fine. */
    static String problem( final JsonObject body ) {
        if ( !body.has( "metadata" ) ) {
            return null;
        }
        final com.google.gson.JsonElement m = body.get( "metadata" );
        if ( !m.isJsonObject() ) {
            return "metadata must be a JSON object.";
        }
        for ( final Map.Entry< String, com.google.gson.JsonElement > e : m.getAsJsonObject().entrySet() ) {
            if ( e.getValue().isJsonNull() ) {
                return "metadata field '" + e.getKey() + "' must not be null; omit the field instead.";
            }
        }
        return null;
    }

    /** Replace overwrites the page's metadata; the default merge lets the caller's fields win. */
    static Map< String, Object > patched( final ParsedPage parsed,
                                       final Map< String, Object > callerMetadata,
                                       final String action ) {
        if ( "replace".equalsIgnoreCase( action ) ) {
            return new LinkedHashMap<>( callerMetadata );
        }
        final Map< String, Object > merged = new LinkedHashMap<>( parsed.metadata() );
        merged.putAll( callerMetadata );
        return merged;
    }
}
