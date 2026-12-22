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

/** MCP tool that deletes one attachment (all its versions) from a page. */
public class DeleteAttachmentTool extends AbstractMcpTool implements AuthorConfigurable {

    public static final String TOOL_NAME = "delete_attachment";

    private final AttachmentWriteService service;

    public DeleteAttachmentTool( final AttachmentWriteService service ) {
        this.service = service;
    }

    @Override
    public String name() {
        return TOOL_NAME;
    }

    @Override
    public void setDefaultAuthor( final String author ) {
        // The caller's identity comes from CallerIdentity; deletion records no author.
    }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > properties = new LinkedHashMap<>();
        properties.put( "slug", AttachmentToolSupport.prop( "string", "Page the attachment belongs to", "ProjectAlpha" ) );
        properties.put( "fileName", AttachmentToolSupport.prop( "string", "Attachment file name to delete", "diagram.png" ) );
        properties.put( "confirm", AttachmentToolSupport.prop( "boolean",
                "Must be true to confirm the deletion. This is a safety guard.", true ) );
        final Map< String, Object > outputSchema = new LinkedHashMap<>();
        outputSchema.put( "type", "object" );
        outputSchema.put( "examples", List.of( Map.of( "deleted", true, "pageName", "ProjectAlpha", "fileName", "diagram.png" ) ) );
        return McpSchema.Tool.builder()
                .name( TOOL_NAME )
                .description( "Permanently delete an attachment (every version) from a page. Requires confirm=true. "
                        + "System pages are refused. Pages that embed the file will show a broken image. "
                        + "Returns {deleted, pageName, fileName}." )
                .inputSchema( new McpSchema.JsonSchema( "object", properties,
                        List.of( "slug", "fileName", "confirm" ), null, null, null ) )
                .outputSchema( outputSchema )
                .annotations( new McpSchema.ToolAnnotations( null, false, true, false, null, null ) )
                .build();
    }

    @Override
    protected McpSchema.CallToolResult doExecute( final Map< String, Object > arguments ) throws Exception {
        final String slug = McpToolUtils.getString( arguments, "slug" );
        final String fileName = McpToolUtils.getString( arguments, "fileName" );
        if ( !McpToolUtils.getBoolean( arguments, "confirm" ) ) {
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON, "Delete not confirmed",
                    "Set confirm=true to confirm you want to delete '" + slug + "/" + fileName + "'." );
        }
        try {
            service.delete( AttachmentToolSupport.caller(), slug, fileName );
        } catch ( final AttachmentRefusedException e ) {
            AttachmentToolSupport.logRefusal( TOOL_NAME, e );
            return AttachmentToolSupport.refused( e );
        }
        McpAudit.logWrite( TOOL_NAME, "deleted", slug + "/" + fileName, CallerIdentity.authorOrDefault() );
        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "deleted", true );
        result.put( "pageName", slug );
        result.put( "fileName", fileName );
        return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, result );
    }
}
