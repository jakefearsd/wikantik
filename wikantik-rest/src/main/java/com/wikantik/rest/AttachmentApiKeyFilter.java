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

import com.wikantik.auth.apikeys.ApiCallEvent;
import com.wikantik.auth.apikeys.ApiKeyService;
import jakarta.servlet.http.HttpServletRequest;

import java.util.function.Supplier;

/**
 * Bearer API keys on {@code /api/attachments/*}: a key must cover {@code mcp_admin} (so also the legacy {@code mcp} and
 * {@code all}); {@link AttachmentResource} then authorizes from the key's scope. See {@link BearerScopeFilter} for the
 * answers to every other key.
 */
public class AttachmentApiKeyFilter extends BearerScopeFilter {

    static final String SCOPE_BODY = "{\"error\":\"Key not authorized for attachments\"}";

    /** The container's constructor; {@link #init} wires the key service from the engine. */
    public AttachmentApiKeyFilter() {
        this( null );
    }

    AttachmentApiKeyFilter( final Supplier< ApiKeyService > keys ) {
        super( "Attachment", ApiKeyService.Scope.MCP_ADMIN, SCOPE_BODY, keys );
    }

    /** As {@code AttachmentUploadRules.parsePath} reads the path: a last segment with a dot is a file. */
    @Override
    String route( final HttpServletRequest request ) {
        final String target = ApiCallEvent.pathAfter( request, "/api/attachments/" );
        final int slash = target.lastIndexOf( '/' );
        return slash >= 0 && target.indexOf( '.', slash ) >= 0 ? "/api/attachments/{page}/{file}" : "/api/attachments/{page}";
    }
}
