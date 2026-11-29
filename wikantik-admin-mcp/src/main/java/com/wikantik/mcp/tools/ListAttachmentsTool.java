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

import com.wikantik.api.core.Attachment;
import com.wikantik.attachment.AttachmentRefusedException;
import com.wikantik.attachment.AttachmentWriteService;
import com.wikantik.mcp.AbstractMcpTool;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** MCP tool that lists a page's attachments. */
public class ListAttachmentsTool extends AbstractMcpTool {

    public static final String TOOL_NAME = "list_attachments";

    private final AttachmentWriteService service;

    public ListAttachmentsTool( final AttachmentWriteService service ) {
        this.service = service;
    }

    @Override
    public String name() {
        return TOOL_NAME;
    }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > properties = new LinkedHashMap<>();
        properties.put( "slug", AttachmentToolSupport.prop( "string",
                "Page name whose attachments to list", "ProjectAlpha" ) );
        final Map< String, Object > outputSchema = new LinkedHashMap<>();
        outputSchema.put( "type", "object" );
        outputSchema.put( "examples", List.of( Map.of( "page", "ProjectAlpha", "count", 1, "attachments", List.of( Map.of(
                "name", "ProjectAlpha/diagram.png", "fileName", "diagram.png", "size", 2048, "version", 1,
                "lastModified", "2026-11-28T10:00:00Z", "url", "/attach/ProjectAlpha/diagram.png",
                "author", "claude-code" ) ) ) ) );
        return McpSchema.Tool.builder()
                .name( TOOL_NAME )
                .description( "List the files attached to a page (images, documents). Returns {page, attachments:[{name, "
                        + "fileName, size, version, lastModified, url, author}], count}. Read-only." )
                .inputSchema( new McpSchema.JsonSchema( "object", properties, List.of( "slug" ), null, null, null ) )
                .outputSchema( outputSchema )
                .annotations( READ_ONLY_ANNOTATIONS )
                .build();
    }

    @Override
    protected McpSchema.CallToolResult doExecute( final Map< String, Object > arguments ) throws Exception {
        final String slug = McpToolUtils.getString( arguments, "slug" );
        final List< Attachment > list;
        try {
            list = service.list( AttachmentToolSupport.caller(), slug );
        } catch ( final AttachmentRefusedException e ) {
            AttachmentToolSupport.logRefusal( TOOL_NAME, e );
            return AttachmentToolSupport.refused( e );
        }
        final List< Map< String, Object > > items = list.stream().map( a -> AttachmentToolSupport.toMap( slug, a ) ).toList();
        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "page", slug );
        result.put( "attachments", items );
        result.put( "count", items.size() );
        return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, result );
    }
}
