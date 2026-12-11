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
import com.wikantik.attachment.AttachmentWriteService.Reason;

/** The file-name checks behind {@link AttachmentWriteService}, each throwing the refusal a caller sees. */
final class AttachmentFileNameRules {

    static final String NAME_RULE = "Use only a-zA-Z0-9._- (max 40 chars, exactly one period).";

    private AttachmentFileNameRules() { }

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
}
