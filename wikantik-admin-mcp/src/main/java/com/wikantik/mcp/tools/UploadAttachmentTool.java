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
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.ByteArrayInputStream;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP tool that attaches a base64-encoded file (typically an image) to an existing page. The write rules,
 * including the operator's upload policy, live in {@link AttachmentWriteService}; this class owns the base64 transport.
 */
public class UploadAttachmentTool extends AbstractMcpTool implements AuthorConfigurable {

    private static final Logger LOG = LogManager.getLogger( UploadAttachmentTool.class );
    public static final String TOOL_NAME = "upload_attachment";
    /** Hard ceiling on the decoded size, whatever the operator policy allows. */
    public static final int MAX_BYTES = 10 * 1024 * 1024;
    /** Longest base64 text worth decoding: the encoding of MAX_BYTES, plus room for line breaks and a data: prefix. */
    private static final long MAX_ENCODED_CHARS = ( ( MAX_BYTES + 2L ) / 3 ) * 4 + 64 * 1024;

    /** Extensions whose {@code markdown} answer is an image embed ({@code ![..](..)}); any other file gets a plain link. */
    private static final java.util.Set< String > IMAGE_EXTENSIONS =
            java.util.Set.of( "png", "jpg", "jpeg", "gif", "webp", "avif", "bmp" );

    private final AttachmentWriteService service;

    public UploadAttachmentTool( final AttachmentWriteService service ) {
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
        properties.put( "slug", AttachmentToolSupport.prop( "string",
                "Name of an existing page to attach the file to (create it first with write_pages)", "ProjectAlpha" ) );
        properties.put( "fileName", AttachmentToolSupport.prop( "string",
                "File name: a-zA-Z0-9._- only, max 40 chars, exactly one period (e.g. diagram-1.png)", "diagram-1.png" ) );
        properties.put( "contentBase64", AttachmentToolSupport.prop( "string",
                "The file bytes, base64-encoded (standard or MIME; a leading data:<type>;base64, prefix is accepted). "
                        + "Decoded size is capped at 10 MiB and by the wiki's upload policy.",
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==" ) );
        properties.put( "contentType", AttachmentToolSupport.prop( "string",
                "MIME type of the file (informational only; the file name's extension decides the type)", "image/png" ) );
        properties.put( "changeNote", AttachmentToolSupport.prop( "string",
                "Optional note recorded with this version", "Add architecture diagram" ) );
        properties.put( "overwrite", AttachmentToolSupport.prop( "boolean",
                "If true and the file already exists, store a new version; default false refuses", false ) );

        final Map< String, Object > outputSchema = new LinkedHashMap<>();
        outputSchema.put( "type", "object" );
        outputSchema.put( "examples", List.of( Map.of( "uploaded", true, "pageName", "ProjectAlpha",
                "fileName", "diagram-1.png", "size", 68, "version", 1, "url", "/attach/ProjectAlpha/diagram-1.png",
                "markdown", "![diagram-1](diagram-1.png)" ) ) );

        return McpSchema.Tool.builder()
                .name( TOOL_NAME )
                .description( "Attach a file (usually an image) to an existing page. Paste the returned 'markdown' into the "
                        + "page body to show the image (for a non-image file it is a plain link); it resolves on the page the file is attached to. Refuses system "
                        + "pages, invalid names, content over 10 MiB or outside the wiki's upload policy, and an existing "
                        + "name unless overwrite=true. Returns {uploaded, pageName, fileName, size, version, url, markdown}." )
                .inputSchema( new McpSchema.JsonSchema( "object", properties,
                        List.of( "slug", "fileName", "contentBase64" ), null, null, null ) )
                .outputSchema( outputSchema )
                .annotations( new McpSchema.ToolAnnotations( null, false, false, false, null, null ) )
                .build();
    }

    @Override
    protected McpSchema.CallToolResult doExecute( final Map< String, Object > arguments ) throws Exception {
        final String slug = McpToolUtils.getString( arguments, "slug" );
        final String fileName = McpToolUtils.getString( arguments, "fileName" );
        final String encoded = McpToolUtils.getString( arguments, "contentBase64" );
        final String changeNote = McpToolUtils.getString( arguments, "changeNote" );
        final boolean overwrite = McpToolUtils.getBoolean( arguments, "overwrite" );

        final Content content = readContent( slug, fileName, encoded );
        if ( content.refusal() != null ) {
            return content.refusal();
        }
        final byte[] bytes = content.bytes();
        final AttachmentWriteService.Stored stored;
        try {
            stored = service.upload( AttachmentToolSupport.caller(), slug, fileName, bytes.length, changeNote, overwrite,
                    new ByteArrayInputStream( bytes ) );
        } catch ( final AttachmentRefusedException e ) {
            AttachmentToolSupport.logRefusal( TOOL_NAME, e );
            return AttachmentToolSupport.refused( e );
        }
        McpAudit.logWrite( TOOL_NAME, "uploaded", slug + "/" + fileName, CallerIdentity.authorOrDefault() );

        final String base = fileName.substring( 0, fileName.lastIndexOf( '.' ) );
        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "uploaded", true );
        result.put( "pageName", slug );
        result.put( "fileName", fileName );
        result.put( "size", stored.size() );
        result.put( "version", stored.version() );
        result.put( "url", AttachmentToolSupport.url( slug, fileName ) );
        final String ext = fileName.substring( fileName.lastIndexOf( '.' ) + 1 ).toLowerCase( java.util.Locale.ROOT );
        final boolean image = IMAGE_EXTENSIONS.contains( ext );
        result.put( "markdown", ( image ? "!" : "" ) + "[" + base + "](" + fileName + ")" );
        return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, result );
    }

    /** Decoded bytes, or the refusal to return instead. */
    private record Content( byte[] bytes, McpSchema.CallToolResult refusal ) {
        static Content refused( final McpSchema.CallToolResult refusal ) {
            return new Content( null, refusal );
        }
    }

    /** Decodes the payload and applies the transport's own size ceiling; the service applies the operator's policy. */
    private static Content readContent( final String slug, final String fileName, final String encoded ) {
        final McpSchema.CallToolResult tooLarge = tooLargeEncoded( encoded );
        if ( tooLarge != null ) {
            return Content.refused( tooLarge );
        }
        final byte[] bytes;
        try {
            bytes = decode( encoded );
        } catch ( final IllegalArgumentException e ) {
            LOG.debug( "upload_attachment: invalid base64 for {}/{}: {}", slug, fileName, e.getMessage() );
            return Content.refused( McpToolUtils.errorResult( McpToolUtils.SHARED_GSON,
                    "contentBase64 is not valid base64: " + e.getMessage(),
                    "Send the raw file bytes encoded as standard base64." ) );
        }
        if ( bytes.length > MAX_BYTES ) {
            return Content.refused( sizeRefusal( bytes.length, MAX_BYTES ) );
        }
        return new Content( bytes, null );
    }

    private static McpSchema.CallToolResult tooLargeEncoded( final String encoded ) {
        if ( encoded != null && encoded.length() > MAX_ENCODED_CHARS ) {
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON,
                    "Content exceeds the " + MAX_BYTES + "-byte (10 MiB) limit",
                    "Reduce the file size before encoding it." );
        }
        return null;
    }

    private static McpSchema.CallToolResult sizeRefusal( final long size, final long limit ) {
        return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON,
                "File size " + size + " bytes exceeds the size limit of " + limit + " bytes",
                "Reduce the file size (compress or downscale the image)." );
    }

    /** Decodes standard or MIME base64, tolerating a leading {@code data:<type>;base64,} prefix. */
    static byte[] decode( final String encoded ) {
        if ( encoded == null ) {
            throw new IllegalArgumentException( "contentBase64 is required" );
        }
        String s = encoded.strip();
        if ( s.regionMatches( true, 0, "data:", 0, 5 ) ) {
            final int comma = s.indexOf( ',' );
            if ( comma < 0 ) {
                throw new IllegalArgumentException( "data: URI has no ',' separator" );
            }
            s = s.substring( comma + 1 );
        }
        return Base64.getDecoder().decode( s.replaceAll( "\\s+", "" ) );
    }
}
