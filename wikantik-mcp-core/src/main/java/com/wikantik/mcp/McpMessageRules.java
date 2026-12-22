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
package com.wikantik.mcp;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** JSON-RPC message inspection and error-envelope building used by {@link McpProtocolGuardServlet} and {@link McpErrorBodySanitizer}. */
final class McpMessageRules {

    private static final Logger LOG = LogManager.getLogger( McpMessageRules.class );
    static final int INVALID_REQUEST = -32600;

    private McpMessageRules() {
    }

    /** A message for the first non-object {@code params}/{@code arguments} on a request, or null if none. */
    static String paramsProblem( final String body ) {
        return paramsProblem( parseObject( body ) );
    }

    /** As {@link #paramsProblem(String)} on an already-parsed message (null when the body was no JSON object). */
    static String paramsProblem( final JsonObject msg ) {
        if ( msg == null || !msg.has( "id" ) || !msg.has( "method" ) ) {
            return null;   // not a request that expects a reply: leave it to the SDK
        }
        final JsonElement params = msg.get( "params" );
        if ( params == null || params.isJsonNull() ) {
            return null;
        }
        if ( !params.isJsonObject() ) {
            return "Invalid params: params must be an object";
        }
        final JsonObject p = params.getAsJsonObject();
        final JsonElement meta = p.get( "_meta" );
        if ( isPresent( meta ) && !meta.isJsonObject() ) {
            return "Invalid params: _meta must be an object";
        }
        final JsonElement method = msg.get( "method" );
        return methodParamsProblem( method.isJsonPrimitive() ? method.getAsString() : "", p );
    }

    private static String methodParamsProblem( final String method, final JsonObject p ) {
        final boolean toolsCall = "tools/call".equals( method );
        if ( toolsCall || "prompts/get".equals( method ) ) {
            final JsonElement name = p.get( "name" );
            if ( isPresent( name ) && !( name.isJsonPrimitive() && name.getAsJsonPrimitive().isString() ) ) {
                return "Invalid params: name must be a string";
            }
        }
        if ( toolsCall ) {
            final JsonElement args = p.get( "arguments" );
            if ( isPresent( args ) && !args.isJsonObject() ) {
                return "Invalid params: arguments must be an object";
            }
        }
        return null;
    }

    private static boolean isPresent( final JsonElement e ) {
        return e != null && !e.isJsonNull();
    }

    /** Counts body parses, so a test can prove one POST is parsed once (BH-A18). */
    static final java.util.concurrent.atomic.AtomicLong PARSE_COUNT = new java.util.concurrent.atomic.AtomicLong();

    static JsonObject parseObject( final String body ) {
        PARSE_COUNT.incrementAndGet();
        try {
            final JsonElement root = JsonParser.parseString( body );
            return root.isJsonObject() ? root.getAsJsonObject() : null;
        } catch ( final RuntimeException e ) {
            LOG.debug( "MCP request body is not parseable JSON; the transport will reject it: {}", e.getMessage() );
            return null;
        }
    }

    static JsonElement idOf( final String body ) {
        return idOf( parseObject( body ) );
    }

    static JsonElement idOf( final JsonObject msg ) {
        final JsonElement id = msg == null ? null : msg.get( "id" );
        return id != null && id.isJsonPrimitive() ? id : null;
    }

    /** The id of a POSTed request that expects a reply, else null. */
    static JsonElement replyId( final String body ) {
        return replyId( parseObject( body ) );
    }

    static JsonElement replyId( final JsonObject msg ) {
        if ( msg == null || !msg.has( "method" ) || !msg.has( "id" ) ) {
            return null;
        }
        final JsonElement id = msg.get( "id" );
        return id.isJsonPrimitive() ? id : JsonNull.INSTANCE;
    }

    static String envelope( final int code, final String message, final JsonElement id ) {
        final JsonObject err = new JsonObject();
        err.addProperty( "code", code );
        err.addProperty( "message", message );
        final JsonObject out = new JsonObject();
        out.addProperty( "jsonrpc", "2.0" );
        out.add( "id", id == null ? JsonNull.INSTANCE : id );
        out.add( "error", err );
        return out.toString();
    }
}
