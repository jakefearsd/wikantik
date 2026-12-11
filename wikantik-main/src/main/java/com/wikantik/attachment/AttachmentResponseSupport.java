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
package com.wikantik.attachment;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import com.wikantik.api.core.Attachment;
import jakarta.servlet.http.HttpServletResponse;

/** Download-side helpers for {@link AttachmentServlet}: header quoting, cache/length headers, stream copy. */
final class AttachmentResponseSupport {

    private static final int BUFFER_SIZE = 8192;

    private AttachmentResponseSupport() { }

    /** Makes a file name safe inside an RFC 6266 quoted-string: control characters dropped, {@code "} and {@code \} escaped. */
    static String quoteForHeader( final String fileName ) {
        final StringBuilder sb = new StringBuilder( fileName.length() );
        for( int i = 0; i < fileName.length(); i++ ) {
            final char c = fileName.charAt( i );
            if( Character.isISOControl( c ) ) {
                continue;
            }
            if( c == '"' || c == '\\' ) {
                sb.append( '\\' );
            }
            sb.append( c );
        }
        return sb.toString();
    }

    /** Adds Last-Modified, the no-cache pair for non-cacheable attachments, and the content length when known. */
    static void addCacheAndLengthHeaders( final HttpServletResponse res, final Attachment att ) {
        res.addDateHeader("Last-Modified",att.getLastModified().getTime());

        if( !att.isCacheable() ) {
            res.addHeader( "Pragma", "no-cache" );
            res.addHeader( "Cache-control", "no-cache" );
        }

        // If a size is provided by the provider, report it.
        if( att.getSize() > Integer.MAX_VALUE ) {
            res.setContentLengthLong( att.getSize() ); // an (int) cast would wrap to a wrong or negative length
        } else if( att.getSize() >= 0 ) {
            res.setContentLength( (int)att.getSize() );
        }
    }

    /** Copies {@code in} to {@code out} in {@value #BUFFER_SIZE}-byte chunks. */
    static void copy( final InputStream in, final OutputStream out ) throws IOException {
        int read;
        final byte[] buffer = new byte[ BUFFER_SIZE ];

        while( ( read = in.read( buffer ) ) > -1 ) {
            out.write( buffer, 0, read );
        }
    }
}
