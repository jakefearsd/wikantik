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
import com.wikantik.mcp.tools.McpTool;
import com.wikantik.mcp.tools.McpToolUtils;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.apache.logging.log4j.CloseableThreadContext;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.function.Supplier;

/**
 * Wraps one MCP {@code tools/call} with an INFO-level audit line so admins can see which tool ran,
 * by which client, how long it took, and whether the tool returned an error envelope
 * ({@code CallToolResult.isError}) or threw — none of which is visible in the access log alone.
 * Shared by the admin and knowledge endpoints.
 */
public final class AuditedToolCall {

    private static final Logger LOG = LogManager.getLogger( AuditedToolCall.class );

    private AuditedToolCall() {
    }

    /**
     * Runs {@code call} and writes the audit line. The request's {@code trace.id} is in the log context throughout, so
     * also on the lines the tool logs and the calls it makes.
     *
     * @param logTag         line prefix, e.g. {@code "MCP"} or {@code "Knowledge MCP"}
     * @param server         the {@code mcp.server} value of the {@code mcp_tool_called} event: {@code "admin"}
     *                       or {@code "knowledge"}
     * @param tool           the tool being called (its name is logged)
     * @param exchange       the session exchange, source of the client name; may be null
     * @param surfaceOrNull  {@code "read"}/{@code "write"} for the admin endpoint; null omits the
     *                       {@code surface=} field
     * @param call           executes the tool; a runtime exception or any other Error is logged ({@code threw=})
     *                       and rethrown; a StackOverflowError is logged and answered with an {@code isError}
     *                       result, so the client always gets a reply
     */
    public static McpSchema.CallToolResult run( final String logTag, final String server,
                                                final McpTool tool,
                                                final McpSyncServerExchange exchange,
                                                final String surfaceOrNull,
                                                final Supplier< McpSchema.CallToolResult > call ) {
        try ( CloseableThreadContext.Instance ignored =
                      CloseableThreadContext.put( TraceHeaders.TRACE_ID_KEY, McpCallContext.traceIdOf( exchange ) ) ) {
            return runInTrace( logTag, server, tool, exchange, surfaceOrNull, call );
        }
    }

    private static McpSchema.CallToolResult runInTrace( final String logTag, final String server,
                                                        final McpTool tool,
                                                        final McpSyncServerExchange exchange,
                                                        final String surfaceOrNull,
                                                        final Supplier< McpSchema.CallToolResult > call ) {
        final long t0 = System.nanoTime();
        McpSchema.CallToolResult result = null;
        Throwable thrown = null;
        try {
            result = call.get();
            return result;
        } catch ( final RuntimeException re ) {
            thrown = re;
            throw re;
        } catch ( final StackOverflowError err ) {
            // A StackOverflowError escaping the SDK handler leaves the client with no reply at all; the JVM is intact.
            thrown = err;
            LOG.error( "{} tool {} failed with {}", logTag, tool.name(), err.getClass().getSimpleName(), err );
            result = McpToolUtils.errorResult( McpToolUtils.SHARED_GSON,
                    "internal error (see server log)" );
            return result;
        } catch ( final Error err ) {
            // OutOfMemoryError, LinkageError and the other VirtualMachineErrors are not ours to answer: report and propagate.
            thrown = err;
            throw err;
        } finally {
            final long ms = ( System.nanoTime() - t0 ) / 1_000_000L;
            final McpCallEvent.Caller caller = McpCallEvent.Caller.of( exchange );
            final String client = caller.clientName();
            final String surface = surfaceOrNull == null ? "" : " surface=" + surfaceOrNull;
            final boolean isError = result != null && Boolean.TRUE.equals( result.isError() );
            McpCallEvent.emit( server, tool.name(), caller,
                    thrown == null && !isError,
                    System.nanoTime() - t0, McpCallEvent.responseBytes( result ),
                    thrown != null ? thrown.getClass().getSimpleName() : isError ? "tool_error" : null );
            if ( thrown != null ) {
                LOG.info( "{} tools/call name={} client={}{} durationMs={} threw={}",
                        logTag, tool.name(), client, surface, ms, thrown.getClass().getSimpleName() );
            } else {
                LOG.info( "{} tools/call name={} client={}{} durationMs={} isError={}",
                        logTag, tool.name(), client, surface, ms, isError );
            }
        }
    }
}
