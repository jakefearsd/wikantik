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

import com.wikantik.api.observability.TraceHeaders;
import com.wikantik.auth.apikeys.ApiKeyPrincipalRequest;
import com.wikantik.auth.apikeys.ApiKeyService;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.logging.log4j.ThreadContext;

import java.util.HashMap;
import java.util.Map;

/**
 * What a tool call needs to know of the HTTP request it came in: the caller's verified key and the trace id. The SDK
 * runs tools on another thread, where neither the request nor its log context can be seen, so both travel in the
 * {@link McpTransportContext}, which {@link McpEndpointBootstrapper} has every endpoint fill for each request.
 */
public final class McpCallContext {

    /** The {@link McpTransportContext} key under which the request's verified API key record travels. */
    public static final String KEY = ApiKeyPrincipalRequest.ATTR_API_KEY_RECORD;

    private McpCallContext() {
    }

    /** Called by the SDK on the request's own thread. */
    public static McpTransportContext of( final HttpServletRequest request ) {
        final Map< String, Object > carried = new HashMap<>();
        if ( request.getAttribute( KEY ) instanceof ApiKeyService.Record key ) {
            carried.put( KEY, key );
        }
        final String trace = ThreadContext.get( TraceHeaders.TRACE_ID_KEY );
        if ( trace != null ) {
            carried.put( TraceHeaders.TRACE_ID_KEY, trace );
        }
        return McpTransportContext.create( carried );
    }

    /** The verified key the call behind {@code exchange} came with; null for a caller let in without one. */
    public static ApiKeyService.Record keyOf( final McpSyncServerExchange exchange ) {
        return carried( exchange, KEY ) instanceof ApiKeyService.Record key ? key : null;
    }

    /** The trace id of the request behind {@code exchange}, or a new one when it brought none. */
    static String traceIdOf( final McpSyncServerExchange exchange ) {
        return carried( exchange, TraceHeaders.TRACE_ID_KEY ) instanceof String trace ? trace : TraceHeaders.newTraceId();
    }

    private static Object carried( final McpSyncServerExchange exchange, final String name ) {
        final McpTransportContext context = exchange == null ? null : exchange.transportContext();
        return context == null ? null : context.get( name );
    }
}
