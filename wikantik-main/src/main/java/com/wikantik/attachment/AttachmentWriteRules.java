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

import com.wikantik.api.attachment.AttachmentNameValidator;
import com.wikantik.api.core.Page;
import com.wikantik.attachment.AttachmentWriteService.Reason;
import com.wikantik.util.WikiPageNameValidator;

/** The stateless checks behind {@link AttachmentWriteService}, each throwing the refusal a caller sees. */
final class AttachmentWriteRules {

    static final String NAME_RULE = "Use only a-zA-Z0-9._- (max 40 chars, exactly one period).";

    private AttachmentWriteRules() { }

    /** A page name is present; for an agent it must also be a valid page name (no separators, no traversal). */
    static void requirePageName( final boolean agent, final String pageName ) throws AttachmentRefusedException {
        if ( pageName == null || pageName.isBlank() ) {
            throw new AttachmentRefusedException( Reason.INVALID, "Page name is required", null );
        }
        if ( agent ) {
            try {
                WikiPageNameValidator.requireValid( pageName, "page name" );
            } catch ( final IllegalArgumentException e ) {
                throw new AttachmentRefusedException( Reason.INVALID, e.getMessage(), null );
            }
        }
    }

    /**
     * The looked-up page exists and, for an agent, carries exactly the requested name: the attachment manager resolves
     * the parent through a case-folding link cleaner, so only the canonical spelling is safe to hand to it.
     */
    static void requireFound( final boolean agent, final String pageName, final Page page )
            throws AttachmentRefusedException {
        if ( page == null || agent && !pageName.equals( page.getName() ) ) {
            throw new AttachmentRefusedException( Reason.NOT_FOUND,
                    "Page not found: " + pageName + ( agent ? " (page names are case-sensitive)" : "" ),
                    "Create the page first (write_pages on the admin MCP), then attach files to it." );
        }
    }

    static AttachmentRefusedException systemPage( final String pageName ) {
        return new AttachmentRefusedException( Reason.FORBIDDEN,
                "Attachments of system page " + pageName + " are managed by the wiki; agents may not change them",
                "Attach files to an ordinary content page." );
    }

    /**
     * An existing-file name is present and, for an agent, carries no path separator (which would let the lookup reach
     * another page). Deliberately no name-rule check, so legacy non-conforming names stay manageable.
     */
    static void requireExistingName( final boolean agent, final String field, final String fileName )
            throws AttachmentRefusedException {
        if ( fileName == null || fileName.isBlank() ) {
            throw new AttachmentRefusedException( Reason.INVALID, field + " is required", null );
        }
        if ( agent && ( fileName.indexOf( '/' ) >= 0 || fileName.indexOf( '\\' ) >= 0 ) ) {
            throw new AttachmentRefusedException( Reason.INVALID,
                    field + " must not contain '/' or '\\': '" + fileName + "'",
                    "Pass the bare file name; the page is named separately." );
        }
    }

    /**
     * A file name being stored is present and, for every caller, carries no path separator or NUL: such a name would
     * address another page's attachments or be refused late by the storage chokepoint. Applies to session callers too,
     * whose names are otherwise unrestricted (spaces, unicode).
     */
    static void requireStorableName( final String field, final String fileName ) throws AttachmentRefusedException {
        if ( fileName == null || fileName.isBlank() ) {
            throw new AttachmentRefusedException( Reason.INVALID, field + " is required", null );
        }
        if ( fileName.indexOf( '/' ) >= 0 || fileName.indexOf( '\\' ) >= 0 || fileName.indexOf( '\0' ) >= 0 ) {
            throw new AttachmentRefusedException( Reason.INVALID,
                    field + " must not contain '/', '\\' or NUL: '" + fileName.replace( '\0', '?' ) + "'",
                    "Pass the bare file name; the page is named separately." );
        }
    }

    /** A new file name follows the attachment name rule. */
    static void requireValidName( final String field, final String name ) throws AttachmentRefusedException {
        if ( !AttachmentNameValidator.isValid( name ) ) {
            throw new AttachmentRefusedException( Reason.INVALID, "Invalid " + field + " '" + name + "'. " + NAME_RULE,
                    "Rename the file to match, e.g. diagram-1.png." );
        }
    }

    static void requireContent( final long size ) throws AttachmentRefusedException {
        if ( size == 0 ) {
            throw new AttachmentRefusedException( Reason.INVALID, "Content is empty", "The file decoded to zero bytes." );
        }
    }

    /** {@code newName} is present, valid, and keeps {@code oldName}'s extension. */
    static void requireRenameTarget( final String oldName, final String newName ) throws AttachmentRefusedException {
        if ( newName == null || newName.isBlank() ) {
            throw new AttachmentRefusedException( Reason.INVALID, "newName is required", null );
        }
        requireValidName( "newName", newName );
        if ( !AttachmentNameValidator.extensionsMatch( oldName, newName ) ) {
            throw new AttachmentRefusedException( Reason.INVALID,
                    "Extension mismatch: cannot change ." + AttachmentNameValidator.getExtension( oldName )
                            + " to ." + AttachmentNameValidator.getExtension( newName ),
                    "Keep the file's extension." );
        }
    }

    /** The operator's upload policy ({@code wikantik.attachment.maxsize / allowed / forbidden}). */
    static void checkPolicy( final AttachmentUploadPolicy policy, final String fileName, final long size )
            throws AttachmentRefusedException {
        if ( !policy.isSizeAllowed( size ) ) {
            throw new AttachmentRefusedException( Reason.TOO_LARGE,
                    "File exceeds maximum size (" + policy.maxSize() + " bytes)",
                    "Reduce the file size (compress or downscale the image)." );
        }
        if ( !policy.isTypeAllowed( fileName ) ) {
            final String ext = AttachmentNameValidator.getExtension( fileName );
            throw new AttachmentRefusedException( Reason.UNSUPPORTED_TYPE,
                    ( ext.isEmpty() ? "Files without an extension" : "Files of type ." + ext )
                            + " may not be uploaded to this wiki",
                    "The operator's wikantik.attachment.allowed / forbidden policy rejects this extension." );
        }
    }
}
