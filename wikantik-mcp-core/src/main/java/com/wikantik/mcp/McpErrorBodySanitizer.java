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
import com.google.gson.JsonObject;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** Rewrites error bodies from the SDK transport into bare JSON-RPC envelopes. */
final class McpErrorBodySanitizer {

    private static final Logger LOG = LogManager.getLogger( McpErrorBodySanitizer.class );
    /** An SDK-supplied JSON-RPC message at or beyond this length is not trusted to be a vetted message. */
    private static final int MAX_TRUSTED_MESSAGE_CHARS = 200;

    private McpErrorBodySanitizer() {
    }

    /**
     * What to send in place of an error body from the SDK: the body itself when it is already a clean JSON-RPC
     * envelope (or empty), otherwise a bare envelope carrying only the SDK's error code and a vetted message.
     */
    static String sanitizeErrorBody( final int status, final String body ) {
        if ( body == null || body.isBlank() ) {
            return body;
        }
        final JsonObject obj = McpMessageRules.parseObject( body );
        if ( obj != null && obj.get( "error" ) instanceof JsonObject && !obj.has( "stackTrace" ) ) {
            return body;
        }
        int code = McpMessageRules.INVALID_REQUEST;
        String message = status == 404 ? "Session not found" : "Invalid request";
        if ( obj != null && obj.get( "jsonRpcError" ) instanceof JsonObject rpc ) {
            code = rpcCode( rpc, code );
            message = rpcMessage( rpc, message );
        }
        LOG.debug( "MCP transport error body (status {}) replaced by a bare JSON-RPC error", status );
        return McpMessageRules.envelope( code, message, null );
    }

    private static int rpcCode( final JsonObject rpc, final int fallback ) {
        final JsonElement c = rpc.get( "code" );
        if ( c != null && c.isJsonPrimitive() && c.getAsJsonPrimitive().isNumber() ) {
            return c.getAsInt();
        }
        return fallback;
    }

    private static String rpcMessage( final JsonObject rpc, final String fallback ) {
        final JsonElement m = rpc.get( "message" );
        if ( m != null && m.isJsonPrimitive() && m.getAsString().length() < MAX_TRUSTED_MESSAGE_CHARS
                && !m.getAsString().contains( "Exception" ) && !m.getAsString().contains( "$" ) ) {
            return m.getAsString();
        }
        return fallback;
    }
}
