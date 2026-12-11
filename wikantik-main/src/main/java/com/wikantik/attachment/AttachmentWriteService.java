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

import com.wikantik.api.core.Attachment;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.SystemPageRegistry;
import com.wikantik.api.spi.Wiki;
import com.wikantik.core.subsystem.CoreSubsystemBridge;
import com.wikantik.page.subsystem.PageSubsystem;
import com.wikantik.page.subsystem.PageSubsystemBridge;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.function.Predicate;

/**
 * The one set of rules for changing a page's attachments, shared by every surface that writes them: the
 * {@code /api/attachments} REST endpoint and the admin MCP attachment tools. Surfaces only translate their transport
 * (multipart, base64, JSON) into these calls and map {@link AttachmentRefusedException#reason()} onto their own
 * error shape.
 * <p>
 * Two kinds of caller:
 * <ul>
 *   <li>An <strong>agent</strong> ({@link Caller#agent}) holds an admin-scoped credential (an admin MCP session or an
 *       {@code mcp_admin} API key). Its authority comes from that scope, not from page ACLs, so the service supplies
 *       the guard rails: the page must exist in its exact canonical spelling (the attachment manager would otherwise
 *       resolve {@code main} or {@code Left/Menu} to the system pages {@code Main} / {@code LeftMenu}), system pages
 *       are read-only, an existing-file name may not carry a path separator, the attachment must belong to the named
 *       page, new names must be valid, and the operator's upload policy always applies.</li>
 *   <li>A <strong>session</strong> caller ({@link Caller#session}) is a signed-in browser user whose page permission
 *       the surface has already checked. It keeps the legacy behaviour: no agent guard rails, and an admin is exempt
 *       from the upload policy (as in {@code AttachmentServlet}).</li>
 * </ul>
 * Rules for every caller: {@link #list} needs an existing page, a rename keeps the extension and never lands on an
 * existing file, and an upload onto an existing name needs {@code overwrite}.
 */
public final class AttachmentWriteService {

    /** Why a write was refused; each surface maps it to its own status. */
    public enum Reason { INVALID, NOT_FOUND, FORBIDDEN, CONFLICT, TOO_LARGE, UNSUPPORTED_TYPE }

    /**
     * Who is writing.
     *
     * @param author       stored as the attachment's author; null leaves it to the attachment manager
     * @param agent        whether the agent guard rails apply (see the class comment)
     * @param policyExempt whether the operator's upload policy is skipped (only ever a session admin)
     */
    public record Caller( String author, boolean agent, boolean policyExempt ) {

        /** An admin-scoped agent credential; {@code author} is what history shows, e.g. {@code agent:claude-code}. */
        public static Caller agent( final String author ) {
            return new Caller( author, true, false );
        }

        /** A browser session that already passed the page permission check. */
        public static Caller session( final boolean admin ) {
            return new Caller( null, false, admin );
        }
    }

    /** A stored attachment as the surfaces report it. */
    public record Stored( String pageName, String fileName, long size, int version ) {

        static Stored of( final String pageName, final String fileName, final Attachment att, final long fallbackSize ) {
            return att == null
                    ? new Stored( pageName, fileName, fallbackSize, 1 )
                    : new Stored( pageName, fileName, att.getSize(), Math.max( att.getVersion(), 1 ) );
        }
    }

    private final Engine engine;
    private final PageManager pages;
    private final AttachmentManager attachments;
    private final Predicate< String > systemPage;

    @SuppressFBWarnings( value = "EI_EXPOSE_REP2",
            justification = "Engine and managers are shared runtime singletons; the service is bound to them." )
    public AttachmentWriteService( final Engine engine, final PageManager pages, final AttachmentManager attachments,
                                   final Predicate< String > systemPage ) {
        this.engine = engine;
        this.pages = pages;
        this.attachments = attachments;
        this.systemPage = systemPage;
    }

    /** A service over the engine's own managers and system page registry. */
    public static AttachmentWriteService forEngine( final Engine engine ) {
        final SystemPageRegistry registry = CoreSubsystemBridge.fromLegacyEngine( engine ).systemPageRegistry();
        final PageSubsystem.Services page = PageSubsystemBridge.fromLegacyEngine( engine );
        return new AttachmentWriteService( engine, page.pages(), page.attachments(),
                name -> registry != null && registry.isSystemPage( name ) );
    }

    /** The attachments of an existing page. Reading a system page's attachments is allowed. */
    public List< Attachment > list( final Caller caller, final String pageName )
            throws AttachmentRefusedException, ProviderException {
        final Page page = existingPage( caller, pageName, false );
        return attachments.listAttachments( page );
    }

    /**
     * Stores {@code size} bytes from {@code content} as {@code pageName/fileName}.
     *
     * @param changeNote optional note recorded with this version
     * @param overwrite  whether an existing file may get a new version
     */
    public Stored upload( final Caller caller, final String pageName, final String fileName, final long size,
                          final String changeNote, final boolean overwrite, final InputStream content )
            throws AttachmentRefusedException, ProviderException, IOException {
        writablePage( caller, pageName );
        AttachmentFileNameRules.requireStorableName( "fileName", fileName );
        if ( caller.agent() ) {
            AttachmentFileNameRules.requireValidName( "fileName", fileName );
            AttachmentWriteRules.requireContent( size );
        }
        checkPolicy( caller, fileName, size );
        if ( !overwrite && attachments.getAttachmentInfo( pageName + "/" + fileName ) != null ) {
            throw new AttachmentRefusedException( Reason.CONFLICT, "Attachment already exists: " + pageName + "/" + fileName,
                    "Pass overwrite=true to store a new version, or choose another fileName." );
        }
        final Attachment att = Wiki.contents().attachment( engine, pageName, fileName );
        attribute( caller, att );
        if ( changeNote != null && !changeNote.isBlank() ) {
            att.setAttribute( Page.CHANGENOTE, changeNote );
        }
        try {
            attachments.storeAttachment( att, content );
        } catch ( final ProviderException e ) {
            throw refusalFor( e );
        }
        return Stored.of( pageName, fileName, attachments.getAttachmentInfo( pageName + "/" + fileName ), size );
    }

    /** Deletes {@code pageName/fileName} (every version). */
    public void delete( final Caller caller, final String pageName, final String fileName )
            throws AttachmentRefusedException, ProviderException {
        attachments.deleteAttachment( owned( caller, pageName, "fileName", fileName ) );
    }

    /** Renames {@code oldName} to {@code newName} on the same page: the bytes are copied, then the old file deleted. */
    public Stored rename( final Caller caller, final String pageName, final String oldName, final String newName )
            throws AttachmentRefusedException, ProviderException, IOException {
        AttachmentFileNameRules.requireRenameTarget( oldName, newName );
        final Attachment oldAtt = owned( caller, pageName, "oldName", oldName );
        if ( attachments.getAttachmentInfo( pageName + "/" + newName ) != null ) {
            throw new AttachmentRefusedException( Reason.CONFLICT, "Attachment already exists: " + pageName + "/" + newName,
                    "Pick a different newName, or delete the existing file first." );
        }
        final Attachment newAtt = Wiki.contents().attachment( engine, pageName, newName );
        attribute( caller, newAtt );
        try ( InputStream in = attachments.getAttachmentStream( oldAtt ) ) {
            attachments.storeAttachment( newAtt, in );
        }
        attachments.deleteAttachment( oldAtt );
        return Stored.of( pageName, newName, attachments.getAttachmentInfo( pageName + "/" + newName ), 0 );
    }

    // ----- rules -----

    /** The page, which must exist (and, for an agent, be named in its exact spelling and, for a write, not be a system page). */
    private Page existingPage( final Caller caller, final String pageName, final boolean write )
            throws AttachmentRefusedException {
        AttachmentWriteRules.requirePageName( caller.agent(), pageName );
        final Page page = pages.getPage( pageName );
        AttachmentWriteRules.requireFound( caller.agent(), pageName, page );
        if ( write && caller.agent() && systemPage.test( page.getName() ) ) {
            throw AttachmentWriteRules.systemPage( pageName );
        }
        return page;
    }

    /** An agent writes only to an existing, exactly named, non-system page; a session caller was checked already. */
    private void writablePage( final Caller caller, final String pageName ) throws AttachmentRefusedException {
        if ( caller.agent() ) {
            existingPage( caller, pageName, true );
        } else {
            AttachmentWriteRules.requirePageName( false, pageName );
        }
    }

    /**
     * The attachment manager reports a name it will not store as a bare i18n key ({@code attach.unwanted.file});
     * a tool caller must get the resolved text. Any other provider failure is rethrown unchanged.
     */
    private static AttachmentRefusedException refusalFor( final ProviderException e ) throws ProviderException {
        final String key = e.getMessage();
        if ( key == null || !key.startsWith( "attach." ) || !java.util.ResourceBundle.getBundle( "CoreResources" ).containsKey( key ) ) {
            throw e;
        }
        final String text = java.util.ResourceBundle.getBundle( "CoreResources", java.util.Locale.ROOT ).getString( key );
        final Reason reason = "attach.unwanted.file".equals( key ) ? Reason.UNSUPPORTED_TYPE : Reason.INVALID;
        return new AttachmentRefusedException( reason, text, "Rename the file or use an allowed file type." );
    }

    /** The existing attachment {@code pageName/fileName}, which (for an agent) must belong to exactly that page. */
    private Attachment owned( final Caller caller, final String pageName, final String field, final String fileName )
            throws AttachmentRefusedException, ProviderException {
        writablePage( caller, pageName );
        AttachmentFileNameRules.requireExistingName( caller.agent(), field, fileName );
        final Attachment att = attachments.getAttachmentInfo( pageName + "/" + fileName );
        if ( att == null || caller.agent() && !pageName.equals( att.getParentName() ) ) {
            throw new AttachmentRefusedException( Reason.NOT_FOUND, "Attachment not found: " + pageName + "/" + fileName,
                    "Use list_attachments to see the page's files." );
        }
        return att;
    }

    private void checkPolicy( final Caller caller, final String fileName, final long size )
            throws AttachmentRefusedException {
        if ( !caller.policyExempt() ) {
            AttachmentWriteRules.checkPolicy( AttachmentUploadPolicy.fromProperties( engine.getWikiProperties() ),
                    fileName, size );
        }
    }

    private static void attribute( final Caller caller, final Attachment att ) {
        if ( caller.author() != null ) {
            att.setAuthor( caller.author() );
        }
    }
}
