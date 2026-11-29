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

import com.wikantik.attachment.AttachmentWriteService;
import com.wikantik.auth.apikeys.ApiKeyPrincipalRequest;
import com.wikantik.auth.apikeys.ApiKeyService;

import jakarta.servlet.http.HttpServletRequest;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * The authority an {@code mcp_admin} (or {@code all}) API key carries on {@code /api/attachments/*}, split out of
 * {@link AttachmentResource}. A request with no such key is a session caller: {@link #isKey()} is false.
 * <p>
 * A key skips the page ACL, so what it may write is decided by {@link AttachmentWriteService}'s agent guard rails
 * (exact page spelling, no system pages, ownership); this class only identifies the key and logs its writes.
 */
final class AttachmentKeyAuthority {

    private static final Logger LOG = LogManager.getLogger( AttachmentKeyAuthority.class );

    private final ApiKeyService.Record key;

    private AttachmentKeyAuthority( final ApiKeyService.Record key ) {
        this.key = key;
    }

    /**
     * The authority behind this request. The key attribute is set only by {@link AttachmentApiKeyFilter}, which
     * refuses every key whose scope does not cover {@code mcp_admin}; the scope is re-checked here regardless.
     */
    static AttachmentKeyAuthority of( final HttpServletRequest request ) {
        final ApiKeyService.Record rec = request.getAttribute( ApiKeyPrincipalRequest.ATTR_API_KEY_RECORD )
                instanceof ApiKeyService.Record r && r.scope().matches( ApiKeyService.Scope.MCP_ADMIN ) ? r : null;
        return new AttachmentKeyAuthority( rec );
    }

    boolean isKey() {
        return key != null;
    }

    /** The agent caller for a key request, with the key owner as author; otherwise {@code sessionCaller}. */
    AttachmentWriteService.Caller caller( final AttachmentWriteService.Caller sessionCaller ) {
        return key == null ? sessionCaller : AttachmentWriteService.Caller.agent( key.principalLogin() );
    }

    void logWrite( final String what, final String pageName, final String fileName ) {
        if ( key != null ) {
            LOG.info( "Attachment {} via API key: keyId={}, principalLogin={}, page={}, file={}", what, key.id(),
                    key.principalLogin(), pageName, fileName );
        }
    }
}
