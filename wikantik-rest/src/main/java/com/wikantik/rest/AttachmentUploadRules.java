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

import com.wikantik.api.attachment.AttachmentNameValidator;
import com.wikantik.api.core.Attachment;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** The transport name rules and list shapes for an attachment upload, split out of {@link AttachmentResource}. */
final class AttachmentUploadRules {

    private static final String MULTIPART_PREFIX = "multipart/";

    private AttachmentUploadRules() { }

    /** Why the optional {@code name} form field is unusable for this upload, or null when it is fine or absent. */
    static AttachmentRefusal nameRefusal( final String originalFileName, final String namePart ) {
        if ( namePart == null || namePart.isBlank() ) {
            return null;
        }
        if ( !AttachmentNameValidator.isValid( namePart ) ) {
            return new AttachmentRefusal( HttpServletResponse.SC_BAD_REQUEST,
                    "Invalid attachment name. Use only a-zA-Z0-9._- (max 40 chars, exactly one period)." );
        }
        if ( !AttachmentNameValidator.extensionsMatch( originalFileName, namePart ) ) {
            return new AttachmentRefusal( HttpServletResponse.SC_BAD_REQUEST,
                    "Extension mismatch: uploaded file is ." + AttachmentNameValidator.getExtension( originalFileName )
                    + " but name has ." + AttachmentNameValidator.getExtension( namePart ) );
        }
        return null;
    }

    /** The stored file name: the {@code name} form field when given, else the submitted name. */
    static String fileName( final String originalFileName, final String namePart ) {
        return namePart != null && !namePart.isBlank() ? namePart : originalFileName;
    }

    /** Why a request cannot carry an upload (not multipart), or null. Checked before {@code getPart}, which throws. */
    static AttachmentRefusal multipartRefusal( final HttpServletRequest request ) {
        final String contentType = request.getContentType();
        if ( contentType == null
                || !contentType.regionMatches( true, 0, MULTIPART_PREFIX, 0, MULTIPART_PREFIX.length() ) ) {
            return new AttachmentRefusal( HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE,
                    "Attachment upload requires a multipart/form-data request" );
        }
        return null;
    }

    /** The download content type for {@code fileName}, defaulting to octet-stream. */
    static String contentTypeFor( final String fileName ) {
        final String type = java.net.URLConnection.getFileNameMap().getContentTypeFor( fileName );
        return type == null ? "application/octet-stream" : type;
    }

    /** One list entry per attachment, as the list endpoint reports it. */
    static java.util.List< java.util.Map< String, Object > > listEntries(
            final java.util.List< Attachment > attachments ) {
        return attachments.stream().map( att -> {
            final java.util.Map< String, Object > entry = new java.util.LinkedHashMap<>();
            entry.put( "name", att.getName() );
            entry.put( "fileName", att.getFileName() );
            entry.put( "size", att.getSize() );
            entry.put( "version", Math.max( att.getVersion(), 1 ) );
            entry.put( "lastModified", att.getLastModified() );
            return entry;
        } ).toList();
    }

    /** Why the {@code file} part cannot be stored (absent, or no submitted name), or null. */
    static AttachmentRefusal partRefusal( final jakarta.servlet.http.Part filePart ) {
        if ( filePart == null ) {
            return new AttachmentRefusal( HttpServletResponse.SC_BAD_REQUEST, "File part 'file' is required" );
        }
        final String name = filePart.getSubmittedFileName();
        return name == null || name.isBlank()
                ? new AttachmentRefusal( HttpServletResponse.SC_BAD_REQUEST, "File name is required" ) : null;
    }

    /** See {@link AttachmentResource#parseAttachmentPath(String)}. */
    static String[] parsePath( final String path ) {
        final int lastSlash = path.lastIndexOf( '/' );
        if ( lastSlash < 0 ) {
            // Single segment — filename if it has a dot, otherwise page name
            return path.contains( "." )
                    ? new String[] { null, path }
                    : new String[] { path, null };
        }
        final String lastSegment = path.substring( lastSlash + 1 );
        if ( lastSegment.contains( "." ) ) {
            return new String[] { path.substring( 0, lastSlash ), lastSegment };
        }
        return new String[] { path, null };
    }
}
