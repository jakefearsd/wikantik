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

import com.wikantik.auth.apikeys.ApiKeyService;
import jakarta.servlet.http.HttpServletRequest;

import java.util.function.Supplier;

/**
 * Bearer API keys on {@code /api/briefing}: a key must cover {@code mcp_agent}, and {@link BriefingResource} then
 * includes the pages of private clusters. See {@link BearerScopeFilter} for the answers to every other key.
 */
public class BriefingApiKeyFilter extends BearerScopeFilter {

    static final String SCOPE_BODY = "{\"error\":\"Key not authorized for the briefing\"}";

    /** The container's constructor; {@link #init} wires the key service from the engine. */
    public BriefingApiKeyFilter() {
        this( null );
    }

    BriefingApiKeyFilter( final Supplier< ApiKeyService > keys ) {
        super( "Briefing", ApiKeyService.Scope.MCP_AGENT, SCOPE_BODY, keys );
    }

    @Override
    String route( final HttpServletRequest request ) {
        return "/api/briefing";
    }
}
