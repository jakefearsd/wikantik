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
package com.wikantik.knowledge.mcp;

import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.mcp.McpCallContext;
import io.modelcontextprotocol.server.McpSyncServerExchange;

/** Whose eyes a {@code /knowledge-mcp} call reads the wiki with; decided per call, from the caller's key alone. */
enum CallerView {

    /** An anonymous reader: public pages only. */
    GUEST,
    /** A coding agent: also the pages of private clusters, but no page whose own access rule keeps a guest out. */
    AGENT;

    /**
     * The view of the call behind {@code exchange}: {@link #AGENT} when its verified key covers {@code mcp_agent},
     * otherwise (a narrower key, no key, an address admitted without one) {@link #GUEST}.
     */
    static CallerView of( final McpSyncServerExchange exchange ) {
        final ApiKeyService.Record key = McpCallContext.keyOf( exchange );
        return key != null && key.scope().matches( ApiKeyService.Scope.MCP_AGENT ) ? AGENT : GUEST;
    }
}
