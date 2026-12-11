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
package com.wikantik.tools;

import com.google.gson.JsonObject;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;

/** Validation of the {@code search_wiki} JSON body; a null result means the 400 response has been written. */
final class SearchRequestParams {

    private SearchRequestParams() {
    }

    /** The validated query, or null after writing the 400 response. */
    static String queryOf( final JsonObject body, final HttpServletResponse resp ) throws IOException {
        final com.google.gson.JsonElement queryEl = body == null ? null : body.get( "query" );
        if ( queryEl != null && !queryEl.isJsonNull()
                && !( queryEl.isJsonPrimitive() && queryEl.getAsJsonPrimitive().isString() ) ) {
            ToolsHttp.writeJsonError( resp, HttpServletResponse.SC_BAD_REQUEST, "Field 'query' must be a string" );
            return null;
        }
        final String query = queryEl == null || queryEl.isJsonNull() ? null : queryEl.getAsString();
        if ( query == null || query.isBlank() ) {
            ToolsHttp.writeJsonError( resp, HttpServletResponse.SC_BAD_REQUEST, "Field 'query' is required" );
            return null;
        }
        return query;
    }

    /** The validated maxResults (0 when absent), or null after writing the 400 response. */
    static Integer maxResultsOf( final JsonObject body, final HttpServletResponse resp ) throws IOException {
        final com.google.gson.JsonElement maxEl = body.get( "maxResults" );
        if ( maxEl == null || maxEl.isJsonNull() ) {
            return 0;
        }
        // A numeric string ("5") was always accepted (Gson parses it); anything else non-numeric is a 400.
        double d;
        try {
            d = maxEl.isJsonPrimitive() ? maxEl.getAsDouble() : Double.NaN;
        } catch ( final NumberFormatException e ) {
            d = Double.NaN;
        }
        if ( !maxEl.isJsonPrimitive() || maxEl.getAsJsonPrimitive().isBoolean() || Double.isNaN( d ) ) {
            ToolsHttp.writeJsonError( resp, HttpServletResponse.SC_BAD_REQUEST,
                    "Field 'maxResults' must be a number" );
            return null;
        }
        // getAsInt() wraps past 2^31 (4294967298 -> 2); saturate so an out-of-range value stays out of range.
        return d >= Integer.MAX_VALUE ? Integer.MAX_VALUE : d <= Integer.MIN_VALUE ? Integer.MIN_VALUE : ( int ) d;
    }
}
