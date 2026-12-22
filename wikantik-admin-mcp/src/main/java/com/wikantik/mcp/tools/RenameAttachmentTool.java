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

import com.wikantik.attachment.AttachmentRefusedException;
import com.wikantik.attachment.AttachmentWriteService;
import com.wikantik.mcp.AbstractMcpTool;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** MCP tool that renames an attachment (copy to the new name, then delete the old one). */
public class RenameAttachmentTool extends AbstractMcpTool implements AuthorConfigurable {

    public static final String TOOL_NAME = "rename_attachment";

    private final AttachmentWriteService service;

    public RenameAttachmentTool( final AttachmentWriteService service ) {
        this.service = service;
    }

    @Override
    public String name() {
        return TOOL_NAME;
    }

    @Override
    public void setDefaultAuthor( final String author ) {
        // The caller's identity comes from CallerIdentity.
    }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > properties = new LinkedHashMap<>();
        properties.put( "slug", AttachmentToolSupport.prop( "string", "Page the attachment belongs to", "ProjectAlpha" ) );
        properties.put( "oldName", AttachmentToolSupport.prop( "string", "Current attachment file name", "diagram.png" ) );
        properties.put( "newName", AttachmentToolSupport.prop( "string",
                "New file name; same extension, a-zA-Z0-9._- only, max 40 chars, exactly one period", "architecture.png" ) );
        final Map< String, Object > outputSchema = new LinkedHashMap<>();
        outputSchema.put( "type", "object" );
        outputSchema.put( "examples", List.of( Map.of( "renamed", true, "pageName", "ProjectAlpha",
                "oldName", "diagram.png", "newName", "architecture.png", "size", 2048, "version", 1,
                "url", "/attach/ProjectAlpha/architecture.png" ) ) );
        return McpSchema.Tool.builder()
                .name( TOOL_NAME )
                .description( "Rename an attachment on a page. The extension must not change and the new name must not "
                        + "already exist. Pages that embed the old name must be updated by the caller. "
                        + "Returns {renamed, pageName, oldName, newName, size, version, url}." )
                .inputSchema( new McpSchema.JsonSchema( "object", properties,
                        List.of( "slug", "oldName", "newName" ), null, null, null ) )
                .outputSchema( outputSchema )
                .annotations( new McpSchema.ToolAnnotations( null, false, true, false, null, null ) )
                .build();
    }

    @Override
    protected McpSchema.CallToolResult doExecute( final Map< String, Object > arguments ) throws Exception {
        final String slug = McpToolUtils.getString( arguments, "slug" );
        final String oldName = McpToolUtils.getString( arguments, "oldName" );
        final String newName = McpToolUtils.getString( arguments, "newName" );
        final AttachmentWriteService.Stored stored;
        try {
            stored = service.rename( AttachmentToolSupport.caller(), slug, oldName, newName );
        } catch ( final AttachmentRefusedException e ) {
            AttachmentToolSupport.logRefusal( TOOL_NAME, e );
            return AttachmentToolSupport.refused( e );
        }
        McpAudit.logWrite( TOOL_NAME, "renamed", slug + "/" + oldName + "->" + newName, CallerIdentity.authorOrDefault() );

        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "renamed", true );
        result.put( "pageName", slug );
        result.put( "oldName", oldName );
        result.put( "newName", newName );
        result.put( "size", stored.size() );
        result.put( "version", stored.version() );
        result.put( "url", AttachmentToolSupport.url( slug, newName ) );
        return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, result );
    }
}
