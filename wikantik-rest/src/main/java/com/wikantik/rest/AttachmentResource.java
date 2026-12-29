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

import com.google.gson.JsonObject;

import com.wikantik.api.core.Attachment;
import com.wikantik.api.core.Engine;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.api.spi.Wiki;
import com.wikantik.attachment.AttachmentRefusedException;
import com.wikantik.attachment.AttachmentWriteService;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.Part;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;

/**
 * REST controller for attachment operations.
 * <p>
 * Mapped to {@code /api/attachments/*}. Handles:
 * <ul>
 *   <li>{@code GET /api/attachments/PageName} - List attachments for a page</li>
 *   <li>{@code GET /api/attachments/PageName/filename.ext} - Download an attachment</li>
 *   <li>{@code POST /api/attachments/PageName} - Upload an attachment (with optional {@code name} form field)</li>
 *   <li>{@code PUT /api/attachments/PageName/oldname.ext} - Rename an attachment</li>
 *   <li>{@code DELETE /api/attachments/PageName/filename.ext} - Delete an attachment</li>
 * </ul>
 * <p>
 * Path parsing handles hierarchical page names (e.g. {@code docs/admin/ReleaseNotes}):
 * the last path segment containing a period is treated as a filename; everything before
 * it is the page name. If no segment contains a period, the entire path is the page name.
 *
 * <p>Who may call: {@code AttachmentApiKeyFilter} turns a bearer {@code mcp_admin} (or legacy {@code mcp}/{@code all})
 * key into a request with no user principal; such a key skips the page ACL (see {@link #authorize}) and is bound by
 * {@code AttachmentWriteService}'s agent rules instead. Every other caller is checked per page through
 * {@link #checkPagePermission}: {@code view} for list and download, {@code upload}, {@code edit} for rename,
 * {@code delete}. Status codes: 400 bad path or name, 403 refused, 404 unknown page or attachment, 409 conflict,
 * 413 too large, 415 not multipart or a refused type, 500 storage failure (the cause stays in the log).</p>
 */
@RestController
@RequestMapping( "/api/attachments/**" )
public class AttachmentResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( AttachmentResource.class );

    public AttachmentResource( final Engine engine ) {
        super( engine );
    }

    /**
     * Parses an attachment path into {@code [pageName, fileName]}.
     * Filenames always contain a period; page name segments don't.
     * If the last segment has a period, it's a filename; otherwise the entire path is the page name.
     *
     * @param path the raw path after {@code /api/attachments/}
     * @return {@code String[2]}: {@code [pageName, fileName]} where fileName may be {@code null}
     */
    static String[] parseAttachmentPath( final String path ) {
        return AttachmentUploadRules.parsePath( path );
    }

    /**
     * Authorizes {@code action} on a page. A request authenticated by an {@code mcp_admin} (or {@code all}) API key
     * carries admin-MCP authority (the admin MCP with the same key writes any page), so it skips the page ACL check;
     * the request's session is a stateless guest by design and cannot carry that authority. What such a key may
     * touch is decided by {@link AttachmentWriteService} (reads are always allowed, writes get the agent guard
     * rails). Every other caller gets the ordinary {@link #checkPagePermission} decision.
     */
    private boolean authorize( final HttpServletRequest request, final HttpServletResponse response,
                               final String pageName, final String action ) throws IOException {
        return AttachmentKeyAuthority.of( request ).isKey()
                || checkPagePermission( request, response, pageName, action );
    }

    /** The shared write rules, over this servlet's current subsystems. */
    private AttachmentWriteService service() {
        return new AttachmentWriteService( getEngine(), getSubsystems().page().pages(),
                getSubsystems().page().attachments(), this::isSystemPage );
    }

    private void sendRefusal( final HttpServletResponse response, final AttachmentRefusedException e )
            throws IOException {
        sendError( response, AttachmentOperations.statusOf( e.reason() ), e.getMessage() );
    }

    /** {@link #parseOrReject(HttpServletRequest, HttpServletResponse, boolean, String, String)} with one message. */
    private String[] parseOrReject( final HttpServletRequest request, final HttpServletResponse response,
                                    final boolean fileRequired, final String message ) throws IOException {
        return parseOrReject( request, response, fileRequired, message, message );
    }

    /**
     * Parses the request path into {@code [pageName, fileName]}; on a missing path (400 with {@code emptyMessage}) or
     * a missing page name, or missing file name when {@code fileRequired} (400 with {@code partMessage}), sends the
     * error and returns null.
     */
    private String[] parseOrReject( final HttpServletRequest request, final HttpServletResponse response,
                                    final boolean fileRequired, final String emptyMessage,
                                    final String partMessage ) throws IOException {
        final String pathParam = extractPathParam( request );
        if ( pathParam == null || pathParam.isEmpty() ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, emptyMessage );
            return null;
        }
        final String[] parsed = parseAttachmentPath( pathParam );
        if ( parsed[0] == null || parsed[0].isEmpty() || ( fileRequired && parsed[1] == null ) ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, partMessage );
            return null;
        }
        return parsed;
    }


    @GetMapping
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {

        final String[] parsed = parseOrReject( request, response, false, "Page name is required" );
        if ( parsed == null ) return;
        final String pageName = parsed[0];
        final String fileName = parsed[1];

        if ( !AttachmentKeyAuthority.of( request ).isKey() && isHiddenAsMissing( request, pageName ) ) {
            sendNotFound( response, AttachmentOperations.missingPageMessage( pageName, fileName ) );
            return;
        }
        if ( !authorize( request, response, pageName, "view" ) ) return;

        if ( fileName == null ) {
            doListAttachments( AttachmentKeyAuthority.of( request ), pageName, response );
        } else {
            doDownloadAttachment( pageName, fileName, response );
        }
    }

    /**
     * Lists all attachments for the given page.
     */
    private void doListAttachments( final AttachmentKeyAuthority authority, final String pageName,
                                    final HttpServletResponse response ) throws IOException {
        LOG.debug( "GET attachments list: {}", pageName );

        try {
            final AttachmentWriteService.Caller caller = authority.caller( AttachmentWriteService.Caller.session( false ) );
            sendJson( response, AttachmentOperations.listResult( pageName, service().list( caller, pageName ) ) );

        } catch ( final AttachmentRefusedException e ) {
            sendRefusal( response, e );
        } catch ( final Exception e ) {
            LOG.error( "Error listing attachments for {}: {}", pageName, e.getMessage() );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Error listing attachments; see server log" );
        }
    }

    /**
     * Downloads a specific attachment.
     */
    private void doDownloadAttachment( final String pageName, final String fileName,
                                        final HttpServletResponse response ) throws IOException {
        LOG.debug( "GET attachment download: {}/{}", pageName, fileName );

        final AttachmentManager am = getSubsystems().page().attachments();

        try {
            final Attachment att = am.getAttachmentInfo( pageName + "/" + fileName );
            if ( att == null ) {
                sendNotFound( response, "Attachment not found: " + pageName + "/" + fileName );
                return;
            }

            AttachmentOperations.stream( am, att, fileName, response );

        } catch ( final Exception e ) {
            LOG.error( "Error downloading attachment {}/{}: {}", pageName, fileName, e.getMessage() );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Error downloading attachment; see server log" );
        }
    }

    @PostMapping
    protected void doPost( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {

        // For upload, the entire path is the page name (no filename in URL)
        final String[] parsed = parseOrReject( request, response, false, "Page name is required" );
        if ( parsed == null ) return;
        final String pageName = parsed[0];
        if ( !authorize( request, response, pageName, "upload" ) ) return;

        // Guard the content type up front: request.getPart() throws on a
        // non-multipart body, which would otherwise surface as a 500 (e.g. a
        // client POSTing JSON). Return a clean 415 instead.
        final AttachmentRefusal notMultipart = AttachmentUploadRules.multipartRefusal( request );
        if ( notMultipart != null ) {
            sendError( response, notMultipart.status(), notMultipart.message() );
            return;
        }

        LOG.debug( "POST attachment upload: {}", pageName );

        try {
            final Part filePart = request.getPart( "file" );
            final AttachmentRefusal partRefusal = AttachmentUploadRules.partRefusal( filePart );
            if ( partRefusal != null ) {
                sendError( response, partRefusal.status(), partRefusal.message() );
                return;
            }
            final String originalFileName = filePart.getSubmittedFileName();

            // Use the 'name' form field if provided, otherwise fall back to original filename
            final String namePart = request.getParameter( "name" );
            final AttachmentRefusal nameRefusal = AttachmentUploadRules.nameRefusal( originalFileName, namePart );
            if ( nameRefusal != null ) {
                sendError( response, nameRefusal.status(), nameRefusal.message() );
                return;
            }
            final String fileName = AttachmentUploadRules.fileName( originalFileName, namePart );

            final AttachmentKeyAuthority authority = AttachmentKeyAuthority.of( request );
            // A session admin is exempt from the operator's upload policy (as in AttachmentServlet).
            final AttachmentWriteService.Caller caller = authority.caller( AttachmentWriteService.Caller.session(
                    Wiki.context().create( getEngine(), request,
                            Wiki.contents().attachment( getEngine(), pageName, fileName ) ).hasAdminPermissions() ) );
            try ( InputStream in = filePart.getInputStream() ) {
                service().upload( caller, pageName, fileName, filePart.getSize(), null, true, in );
            }
            authority.logWrite( "upload", pageName, fileName );

            sendJson( response, AttachmentOperations.uploadResult( pageName, fileName, filePart.getSize() ) );

        } catch ( final AttachmentRefusedException e ) {
            sendRefusal( response, e );
        } catch ( final Exception e ) {
            if ( HaRoleFilter.answerIfWriteRefused( response, e, "Upload to attachments of " + pageName ) ) {
                return;
            }
            LOG.error( "Error uploading attachment to {}: {}", pageName, e.getMessage() );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Error uploading attachment; see server log" );
        }
    }

    @PutMapping
    protected void doPut( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {

        final String[] parsed = parseOrReject( request, response, true,
                "Page name and current file name are required",
                "Path must include page name and current filename: PageName/oldname.ext" );
        if ( parsed == null ) return;
        final String pageName = parsed[0];
        final String oldName = parsed[1];

        // Rename is a content mutation (the old name disappears), so it requires
        // "edit" rather than "upload" — a user who can add new files but not alter
        // existing content must not be able to replace attachments.
        if ( !authorize( request, response, pageName, "edit" ) ) return;

        LOG.debug( "PUT attachment rename: {}/{}", pageName, oldName );

        try {
            final JsonObject body = readJsonBody( request );
            final String newName = getJsonString( body, "newName" );

            final AttachmentKeyAuthority authority = AttachmentKeyAuthority.of( request );
            final AttachmentWriteService.Stored stored = service().rename(
                    authority.caller( AttachmentWriteService.Caller.session( false ) ), pageName, oldName, newName );
            authority.logWrite( "rename", pageName, oldName + " -> " + newName );

            sendJson( response, AttachmentOperations.renameResult( stored ) );

        } catch ( final AttachmentRefusedException e ) {
            sendRefusal( response, e );
        } catch ( final Exception e ) {
            if ( HaRoleFilter.answerIfWriteRefused( response, e, "Rename in attachments of " + pageName ) ) {
                return;
            }
            LOG.error( "Error renaming attachment {}/{}: {}", pageName, oldName, e.getMessage() );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Error renaming attachment; see server log" );
        }
    }

    @DeleteMapping
    protected void doDelete( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {

        final String[] parsed = parseOrReject( request, response, true, "Page name and file name are required",
                "File name is required in path: PageName/filename.ext" );
        if ( parsed == null ) return;
        final String pageName = parsed[0];
        final String fileName = parsed[1];

        if ( !authorize( request, response, pageName, "delete" ) ) return;

        LOG.debug( "DELETE attachment: {}/{}", pageName, fileName );

        try {
            final AttachmentKeyAuthority authority = AttachmentKeyAuthority.of( request );
            service().delete( authority.caller( AttachmentWriteService.Caller.session( false ) ), pageName, fileName );
            authority.logWrite( "delete", pageName, fileName );

            sendJson( response, AttachmentOperations.deleteResult( pageName, fileName ) );

        } catch ( final AttachmentRefusedException e ) {
            sendRefusal( response, e );
        } catch ( final Exception e ) {
            if ( HaRoleFilter.answerIfWriteRefused( response, e, "Delete in attachments of " + pageName ) ) {
                return;
            }
            LOG.error( "Error deleting attachment {}/{}: {}", pageName, fileName, e.getMessage() );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Error deleting attachment; see server log" );
        }
    }

}
