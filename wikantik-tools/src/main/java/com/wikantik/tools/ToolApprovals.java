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

import com.wikantik.WikiEngine;
import com.wikantik.api.core.Engine;
import com.wikantik.api.managers.PageManager;
import com.wikantik.attestation.ApprovalViews;
import com.wikantik.attestation.AttestationStore;
import com.wikantik.auth.apikeys.ApiKeyPrincipalRequest;
import com.wikantik.auth.apikeys.ApiKeyService;

import jakarta.servlet.http.HttpServletRequest;

import java.util.Collection;
import java.util.Map;
import java.util.Set;

/**
 * The {@code approval} objects of one tool call (DPA-21), by page name: never by a canonical id, so that a copy which
 * keeps another page's id does not show that page's approval. The caller passes only pages its reader may view.
 */
final class ToolApprovals {

    private ToolApprovals() {
    }

    /**
     * One read for all of {@code slugs}; only those in {@code withText}, whose text goes with the answer, name what
     * changed. Empty, and nothing read, while the feature is off: then the engine holds no attestation store.
     */
    static Map< String, Map< String, Object > > bySlug( final Engine engine, final PageManager pages,
                                                        final HttpServletRequest request,
                                                        final Collection< String > slugs,
                                                        final Set< String > withText ) {
        final AttestationStore store = engine instanceof WikiEngine we ? we.getManager( AttestationStore.class ) : null;
        return store == null ? Map.of()
                : new ApprovalViews( store, pages ).bySlug( slugs, withText, maySeePeople( request ) );
    }

    /**
     * The approver, the work item and its link go only to a key that covers {@code mcp_agent}, as on
     * {@code /knowledge-mcp}. A caller let in by address alone carries no key, so gets none of them.
     */
    private static boolean maySeePeople( final HttpServletRequest request ) {
        return request.getAttribute( ApiKeyPrincipalRequest.ATTR_API_KEY_RECORD ) instanceof ApiKeyService.Record key
                && key.scope().matches( ApiKeyService.Scope.MCP_AGENT );
    }
}
