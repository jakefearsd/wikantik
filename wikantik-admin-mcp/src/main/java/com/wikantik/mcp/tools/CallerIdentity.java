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
package com.wikantik.mcp.tools;

import java.util.function.Supplier;

/**
 * The MCP client name of the tool call running on this thread, scoped to that one call.
 *
 * <p>One tool instance serves every client, so the name is never kept in a field of the tool: two clients calling
 * concurrently would be credited with each other's writes. Every write tool reads it from here ({@link
 * DefaultAuthorTool#getDefaultAuthor} included): {@code McpServerInitializer} binds the name around the
 * call and always clears it afterwards, so a call from a client that sent no name sees {@code null}, never the
 * previous caller's name.</p>
 */
public final class CallerIdentity {

    /** Bound to the client name for the duration of a call; bound to null when the client sent none. */
    private static final ScopedValue< String > CLIENT_NAME = ScopedValue.newInstance();

    private CallerIdentity() {
    }

    /**
     * Runs {@code call} with {@code clientName} bound for its duration. A null or blank name binds null, hiding any
     * outer binding: a client that sent no name must never see the previous caller's.
     */
    public static < T > T runAs( final String clientName, final Supplier< T > call ) {
        final String bound = clientName == null || clientName.isBlank() ? null : clientName;
        return ScopedValue.where( CLIENT_NAME, bound ).call( call::get );
    }

    /** The author recorded when a call carries no client name. */
    public static final String DEFAULT_AUTHOR = "mcp-agent";

    /** The client name of the current call, or {@link #DEFAULT_AUTHOR} when the client sent none. */
    public static String authorOrDefault() {
        final String name = clientName();
        return name == null ? DEFAULT_AUTHOR : name;
    }

    /** The client name bound to the current call, or null when the client sent none (or outside any call). */
    public static String clientName() {
        return CLIENT_NAME.isBound() ? CLIENT_NAME.get() : null;
    }
}
