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

import com.wikantik.api.core.Attachment;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.attachment.AttachmentWriteService;

import jakarta.servlet.http.HttpServletResponse;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The storage steps and JSON result shapes of the attachment endpoints, split out of {@link AttachmentResource}. */
final class AttachmentOperations {

    private AttachmentOperations() { }

    static Map< String, Object > listResult( final String pageName, final List< Attachment > attachments ) {
        final List< Map< String, Object > > entries = AttachmentUploadRules.listEntries( attachments );
        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "page", pageName );
        result.put( "attachments", entries );
        result.put( "count", entries.size() );
        return result;
    }

    static Map< String, Object > uploadResult( final String pageName, final String fileName, final long size ) {
        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "success", true );
        result.put( "page", pageName );
        result.put( "fileName", fileName );
        result.put( "size", size );
        return result;
    }

    static Map< String, Object > deleteResult( final String pageName, final String fileName ) {
        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "success", true );
        result.put( "page", pageName );
        result.put( "fileName", fileName );
        return result;
    }

    /** The {@code Content-Disposition} of a download named {@code fileName}: quotes and backslashes escaped, line breaks replaced. */
    static String contentDisposition( final String fileName ) {
        final String safe = fileName.replace( "\r", "_" ).replace( "\n", "_" )
                .replace( "\\", "\\\\" ).replace( "\"", "\\\"" );
        return "attachment; filename=\"" + safe + "\"";
    }

    /** Sends the bytes of {@code att} as a download named {@code fileName}. */
    static void stream( final AttachmentManager am, final Attachment att, final String fileName,
                        final HttpServletResponse response ) throws Exception {
        response.setContentType( AttachmentUploadRules.contentTypeFor( fileName ) );
        response.setHeader( "Content-Disposition", contentDisposition( fileName ) );
        try ( InputStream in = am.getAttachmentStream( att );
              OutputStream out = response.getOutputStream() ) {
            if ( in != null ) {
                in.transferTo( out );
            }
        }
    }

    /** What a list ({@code fileName} null) or a download says when the page does not exist. */
    static String missingPageMessage( final String pageName, final String fileName ) {
        return fileName == null ? "Page not found: " + pageName : "Attachment not found: " + pageName + "/" + fileName;
    }

    /** The HTTP status for a refusal from {@link AttachmentWriteService}. */
    static int statusOf( final AttachmentWriteService.Reason reason ) {
        return switch ( reason ) {
            case INVALID -> HttpServletResponse.SC_BAD_REQUEST;
            case NOT_FOUND -> HttpServletResponse.SC_NOT_FOUND;
            case FORBIDDEN -> HttpServletResponse.SC_FORBIDDEN;
            case CONFLICT -> HttpServletResponse.SC_CONFLICT;
            case TOO_LARGE -> HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE;
            case UNSUPPORTED_TYPE -> HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE;
        };
    }

    static Map< String, Object > renameResult( final AttachmentWriteService.Stored stored ) {
        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "success", true );
        result.put( "page", stored.pageName() );
        result.put( "fileName", stored.fileName() );
        result.put( "size", stored.size() );
        result.put( "version", stored.version() );
        return result;
    }
}
