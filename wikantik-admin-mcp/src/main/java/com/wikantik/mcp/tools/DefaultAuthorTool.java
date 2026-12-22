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

import com.wikantik.mcp.AbstractMcpTool;

/**
 * Base class for write-side MCP tools that attribute saves to the calling
 * agent. Centralises the {@link AuthorConfigurable#setDefaultAuthor} contract
 * and the null/blank guard so subclasses can focus on tool behaviour.
 *
 * <p>The initial default of {@code "mcp-agent"} is used until an MCP client
 * {@code initialize} handshake supplies its {@code clientInfo.name}, which
 * {@code McpServerInitializer} then forwards to every
 * {@link AuthorConfigurable} tool before each call.
 *
 * <p><strong>Thread safety:</strong> one tool instance serves every client, so the author of a call is the client
 * name bound to that call by {@link CallerIdentity}, never a value kept on the tool. The field set by
 * {@link #setDefaultAuthor} is only the fallback for a call that has no client name (tests, or a client that sent
 * none); {@code McpServerInitializer} no longer writes it.
 *
 * <p>Also extends {@link AbstractMcpTool} so the three write-side tools that need
 * this author mixin ({@code mark_page_verified}, {@code update_page}, {@code write_pages})
 * get the shared outer error-envelope template too — Java single inheritance means a
 * subclass can't extend both independently, so the mixin carries it.</p>
 */
public abstract class DefaultAuthorTool extends AbstractMcpTool implements AuthorConfigurable {

    private volatile String defaultAuthor = CallerIdentity.DEFAULT_AUTHOR;

    @Override
    public final void setDefaultAuthor( final String author ) {
        if ( author != null && !author.isBlank() ) {
            this.defaultAuthor = author;
        }
    }

    /** The calling client's name, or the fallback set by {@link #setDefaultAuthor} when the call has none. */
    protected final String getDefaultAuthor() {
        final String caller = CallerIdentity.clientName();
        return caller != null ? caller : defaultAuthor;
    }
}
