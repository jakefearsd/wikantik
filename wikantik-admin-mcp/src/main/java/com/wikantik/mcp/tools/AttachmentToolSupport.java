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

import com.wikantik.api.comments.AgentAuthors;
import com.wikantik.api.core.Attachment;
import com.wikantik.attachment.AttachmentRefusedException;
import com.wikantik.attachment.AttachmentWriteService;
import io.modelcontextprotocol.spec.McpSchema;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.LinkedHashMap;
import java.util.Map;

/** Checks and shaping shared by the four attachment tools. */
final class AttachmentToolSupport {

    private static final Logger LOG = LogManager.getLogger( AttachmentToolSupport.class );

    private AttachmentToolSupport() {
    }

    /** The caller the shared service sees: an agent, stored as {@code agent:<clientName>}, never a bare login-like name. */
    static AttachmentWriteService.Caller caller() {
        return AttachmentWriteService.Caller.agent( AgentAuthors.of( CallerIdentity.clientName() ) );
    }

    /** Records a refused call: an expected outcome the agent is told about, so DEBUG with the reason. */
    static void logRefusal( final String tool, final AttachmentRefusedException e ) {
        LOG.debug( "{} refused ({}): {}", tool, e.reason(), e.getMessage() );
    }

    /** The error result for a refusal by the shared attachment rules. */
    static McpSchema.CallToolResult refused( final AttachmentRefusedException e ) {
        return e.hint() == null
                ? McpToolUtils.errorResult( McpToolUtils.SHARED_GSON, e.getMessage() )
                : McpToolUtils.errorResult( McpToolUtils.SHARED_GSON, e.getMessage(), e.hint() );
    }

    static String url( final String slug, final String fileName ) {
        return "/attach/" + slug + "/" + fileName;
    }

    static int version( final Attachment att ) {
        return Math.max( att.getVersion(), 1 );
    }

    static Map< String, Object > toMap( final String slug, final Attachment att ) {
        final Map< String, Object > m = new LinkedHashMap<>();
        m.put( "name", att.getName() );
        m.put( "fileName", att.getFileName() );
        m.put( "size", att.getSize() );
        m.put( "version", version( att ) );
        m.put( "lastModified", McpToolUtils.formatTimestamp( att.getLastModified() ) );
        m.put( "url", url( slug, att.getFileName() ) );
        m.put( "author", att.getAuthor() );
        return m;
    }

    static Map< String, Object > prop( final String type, final String description, final Object example ) {
        return Map.of( "type", type, "description", description, "examples", java.util.List.of( example ) );
    }
}
