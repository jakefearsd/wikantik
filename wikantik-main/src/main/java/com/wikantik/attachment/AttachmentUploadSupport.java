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
import java.util.List;

import org.apache.commons.fileupload2.core.FileItem;
import org.apache.commons.fileupload2.core.ProgressListener;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.api.core.Context;
import com.wikantik.api.exceptions.RedirectException;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.i18n.InternationalizationManager;
import com.wikantik.preferences.Preferences;
import com.wikantik.ui.progress.ProgressItem;

/** Upload-side helpers for {@link AttachmentServlet}: spool cleanup, name validation, policy, progress tracking. */
final class AttachmentUploadSupport {

    private static final Logger LOG = LogManager.getLogger( AttachmentUploadSupport.class );

    private AttachmentUploadSupport() { }

    /**
     * Removes the temp files Commons FileUpload spooled to disk for large parts. The attachment provider keeps its own
     * copy once stored, so the spool file is never needed after the request, whether the store succeeded or failed.
     */
    static void deleteSpooledItems( final List<FileItem> items ) {
        for( final FileItem item : items ) {
            try {
                item.delete();
            } catch( final IOException e ) {
                LOG.warn( "Could not delete spooled upload temp file for item '{}': {}", item.getFieldName(), e.getMessage(), e );
            }
        }
    }

    /**
     * Validates the uploaded file name, translating the validator's i18n key into a localized redirect message.
     */
    static String validateUploadFileName( final Context context, final String filename, final String errorPage )
            throws RedirectException {
        try {
            return AttachmentManager.validateFileName( filename );
        } catch( final WikiException e ) {
            // this is a kludge, the exception that is caught here contains the i18n key
            // here we have the context available, so we can internationalize it properly :
            throw new RedirectException( Preferences.getBundle( context, InternationalizationManager.CORE_BUNDLE )
                    .getString( e.getMessage() ), errorPage, e );
        }
    }

    /**
     * Applies the size and file-type policy to non-admin uploaders; admins are exempt from both.
     */
    static void enforceUploadPolicy( final AttachmentUploadPolicy uploadPolicy, final Context context, final String filename, final long contentLength,
                                      final String errorPage ) throws RedirectException {
        if( context.hasAdminPermissions() ) {
            return;
        }
        if( !uploadPolicy.isSizeAllowed( contentLength ) ) {
            throw new RedirectException( "File exceeds maximum size (" + uploadPolicy.maxSize() + " bytes)", errorPage );
        }
        if( !uploadPolicy.isTypeAllowed( filename ) ) {
            throw new RedirectException( "Files of this type may not be uploaded to this wiki", errorPage );
        }
    }

    /**
     * Tracks upload progress. The upload thread calls {@link #update}; the progress poller reads
     * {@link #getProgress()} from another thread, hence the volatile counters.
     */
    static final class UploadListener extends ProgressItem implements ProgressListener {
        private volatile long currentBytes;
        private volatile long totalBytes;

        @Override
        public void update( final long recvdBytes, final long totalBytes, final int item) {
            currentBytes = recvdBytes;
            this.totalBytes   = totalBytes;
        }

        @Override
        public int getProgress() {
            return ( int )( ( ( float )currentBytes / totalBytes ) * 100 + 0.5 );
        }
    }
}
