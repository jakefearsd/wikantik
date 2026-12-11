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
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.security.Permission;
import java.util.List;
import java.util.Properties;

import org.apache.commons.fileupload2.core.DiskFileItemFactory;
import org.apache.commons.fileupload2.core.FileItem;
import org.apache.commons.fileupload2.core.FileItemFactory;
import org.apache.commons.fileupload2.core.FileUploadException;
import org.apache.commons.fileupload2.core.ProgressListener;
import org.apache.commons.fileupload2.jakarta.servlet6.JakartaServletFileUpload;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.core.subsystem.CoreSubsystemBridge;
import com.wikantik.api.core.Attachment;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.ContextEnum;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.core.Session;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.exceptions.RedirectException;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.api.providers.WikiProvider;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.AuthorKeys;
import com.wikantik.auth.AuthorizationManager;
import com.wikantik.auth.permissions.PermissionFactory;
import com.wikantik.auth.subsystem.AuthSubsystemBridge;
import com.wikantik.page.subsystem.PageSubsystemBridge;
import com.wikantik.i18n.InternationalizationManager;
import com.wikantik.preferences.Preferences;
import com.wikantik.ui.progress.ProgressItem;
import com.wikantik.ui.progress.ProgressManager;
import com.wikantik.util.HttpUtil;
import com.wikantik.util.TextUtil;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;


/**
 *  This is the chief JSPWiki attachment management servlet.  It is used for
 *  both uploading new content and downloading old content.  It can handle
 *  most common cases, e.g. check for modifications and return 304's as necessary.
 *  <p>
 *  Authentication is done using JSPWiki's normal AAA framework.
 *  <p>
 *  This servlet is also capable of managing dynamically created attachments.
 *
 *
 *  @since 1.9.45.
 */
public class AttachmentServlet extends HttpServlet {

    private static final long serialVersionUID = 3257282552187531320L;
    private static final int BUFFER_SIZE = 8192;

    private transient Engine engine;
    private transient AttachmentManager attachmentManager;
    private transient AuthorizationManager authorizationManager;
    private transient ProgressManager progressManager;

    private static final Logger LOG = LogManager.getLogger( AttachmentServlet.class );
    private static final String HDR_VERSION = "version";

    /** Size/type policy for uploads (shared with the REST upload path). */
    private AttachmentUploadPolicy uploadPolicy = new AttachmentUploadPolicy( null, null, Integer.MAX_VALUE );

    //
    // Not static as DateFormat objects are not thread safe.
    // Used to handle the RFC date format = Sat, 13 Apr 2002 13:23:01 GMT
    //
    //private final DateFormat rfcDateFormat = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z");

    /**
     *  Package-private constructor that accepts manager dependencies directly,
     *  allowing unit tests to inject mocks without booting a full engine.
     *
     *  @param engine the Engine
     *  @param attachmentManager the AttachmentManager to use
     *  @param authorizationManager the AuthorizationManager to use
     *  @param progressManager the ProgressManager to use
     */
    AttachmentServlet( final Engine engine,
                       final AttachmentManager attachmentManager,
                       final AuthorizationManager authorizationManager,
                       final ProgressManager progressManager ) {
        this.engine = engine;
        this.attachmentManager = attachmentManager;
        this.authorizationManager = authorizationManager;
        this.progressManager = progressManager;
    }

    /**
     *  Default constructor used by the servlet container.
     */
    public AttachmentServlet() {
    }

    /**
     *  Initializes the servlet from Engine properties.
     */
    @Override
    public void init( final ServletConfig config ) throws ServletException {
        engine = Wiki.engine().find( config );
        attachmentManager = PageSubsystemBridge.fromLegacyEngine( engine ).attachments();
        authorizationManager = AuthSubsystemBridge.fromLegacyEngine( engine ).authorization();
        progressManager = com.wikantik.core.subsystem.CoreSubsystemBridge.fromLegacyEngine( engine ).progressManager();
        final Properties props = CoreSubsystemBridge.fromLegacyEngine( engine ).properties().asProperties();
        uploadPolicy = AttachmentUploadPolicy.fromProperties( props );
        // Uploads spool through DiskFileItemFactory with no repository, i.e. java.io.tmpdir; there is
        // deliberately no <workDir>/attach-tmp directory.
        LOG.debug( "UploadServlet initialized." );
    }

    /**
     *  Creates a Context for the given request. Package-private so that tests
     *  can override via Mockito spy.
     */
    Context createContext( final HttpServletRequest req, final String requestContext ) {
        return Wiki.context().create( engine, req, requestContext );
    }

    /**
     *  Finds or creates a Session for the given request. Package-private so that tests
     *  can override via Mockito spy.
     */
    Session findSession( final HttpServletRequest req ) {
        return Wiki.session().find( engine, req );
    }

    /**
     *  Sets the allowed/forbidden extension patterns and max upload size.
     *  Package-private so unit tests can configure these without calling {@link #init}.
     */
    void setUploadConstraints( final String[] allowedPatterns, final String[] forbiddenPatterns, final long maxSize ) {
        this.uploadPolicy = new AttachmentUploadPolicy( allowedPatterns, forbiddenPatterns, maxSize );
    }

    /**
     *  Implements the OPTIONS method.
     *
     *  @param req The servlet request
     *  @param res The servlet response
     */

    @Override
    protected void doOptions( final HttpServletRequest req, final HttpServletResponse res ) {
        res.setHeader( "Allow", "GET, PUT, POST, OPTIONS, PROPFIND, PROPPATCH, MOVE, COPY, DELETE");
        res.setStatus( HttpServletResponse.SC_OK );
    }

    /**
     *  Serves a GET with two parameters: 'wikiname' specifying the wikiname
     *  of the attachment, 'version' specifying the version indicator.
     *
     */
    // Error messages here are English-only.
    @Override
    public void doGet( final HttpServletRequest  req, final HttpServletResponse res ) throws IOException {
        final Context context = createContext( req, ContextEnum.PAGE_ATTACH.getRequestContext() );
        final AttachmentManager mgr = attachmentManager;
        final AuthorizationManager authmgr = authorizationManager;
        final String version = req.getParameter( HDR_VERSION );
        final String nextPage = req.getParameter( "nextpage" );
        final String page = context.getPage().getName();
        int ver = WikiProvider.LATEST_VERSION;

        if( page == null ) {
            LOG.info( "Invalid attachment name." );
            res.sendError( HttpServletResponse.SC_BAD_REQUEST );
            return;
        }

        // Defence in depth: instruct browsers never to MIME-sniff attachment payloads.
        // Combined with the forced 'attachment' disposition on active-content types in
        // getContentDisposition(), this blocks stored-XSS via uploaded HTML/SVG/XML.
        res.setHeader( "X-Content-Type-Options", "nosniff" );

        try( OutputStream out = res.getOutputStream() ) {
            LOG.debug("Attempting to download att {}, version {}", page, version);
            if( version != null ) {
                ver = Integer.parseInt( version );
            }

            final Attachment att = mgr.getAttachmentInfo( page, ver );
            if( att != null ) {
                serveExistingAttachment( context, req, res, out, mgr, authmgr, att, nextPage );
            } else {
                final String msg = "Attachment '" + page + "', version " + ver + " does not exist.";
                LOG.info( msg );
                res.sendError( HttpServletResponse.SC_NOT_FOUND, msg );
            }
        } catch( final ProviderException pe ) {
            LOG.debug("Provider failed while reading", pe);
            //
            //  This might fail, if the response is already committed.  So in that
            //  case we just log it.
            //
            LOG.warn( "Provider failed while reading attachment {}: {}", page, pe.getMessage(), pe );
            sendError( res, "Provider error; see server log" );
        } catch( final NumberFormatException nfe ) {
            LOG.warn( "Invalid version number: {}", version );
            res.sendError( HttpServletResponse.SC_BAD_REQUEST, "Invalid version number" );
        } catch( final SocketException se ) {
            //
            //  These are very common in download situations due to aggressive
            //  clients.  No need to try and send an error.
            //
            LOG.debug( "I/O exception during download", se );
        } catch( final IOException ioe ) {
            //
            //  Client dropped the connection or something else happened.
            //  We don't know where the error came from, so we'll at least
            //  try to send an error and catch it quietly if it doesn't quite work.
            //
            LOG.debug( "I/O exception during download", ioe );
            LOG.warn( "I/O error serving attachment {}: {}", page, ioe.getMessage(), ioe );
            sendError( res, "Error; see server log" );
        }
    }

    /**
     *  Checks permission and freshness for an existing attachment, then streams it to the
     *  client (or redirects to {@code nextPage} once the transfer is done). Split out of
     *  {@link #doGet(HttpServletRequest, HttpServletResponse)} to keep that method's
     *  complexity in check.
     */
    private void serveExistingAttachment( final Context context, final HttpServletRequest req, final HttpServletResponse res,
                                           final OutputStream out, final AttachmentManager mgr, final AuthorizationManager authmgr,
                                           final Attachment att, final String nextPage ) throws IOException, ProviderException {
        //
        //  Check if the user has permission for this attachment
        //
        final Permission permission = PermissionFactory.getPagePermission( att, "view" );
        if( !authmgr.checkPermission( context.getWikiSession(), permission ) ) {
            LOG.debug("User does not have permission for this");
            res.sendError( HttpServletResponse.SC_FORBIDDEN );
            return;
        }

        //
        //  Check if the client already has a version of this attachment.
        //
        if( HttpUtil.checkFor304( req, att.getName(), att.getLastModified() ) ) {
            LOG.debug( "Client has latest version already, sending 304..." );
            res.sendError( HttpServletResponse.SC_NOT_MODIFIED );
            return;
        }

        final String mimetype = AttachmentContentTypes.mimeTypeOf( context, att.getFileName() );
        res.setContentType( mimetype );

        final String contentDisposition = getContentDisposition( att, mimetype );
        res.addHeader( "Content-Disposition", contentDisposition );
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

        try( InputStream  in = mgr.getAttachmentStream( context, att ) ) {
            int read;
            final byte[] buffer = new byte[ BUFFER_SIZE ];

            while( ( read = in.read( buffer ) ) > -1 ) {
                out.write( buffer, 0, read );
            }
        }
        LOG.debug( "Attachment {} sent to {} on {}", att.getFileName(), req.getRemoteUser(), HttpUtil.getRemoteAddress(req) );
        if( nextPage != null ) {
            // Validate the RAW value first — encoding it beforehand (as this used to do) lets a
            // protocol-relative "//evil.com" survive, since the encoder keeps '/' unescaped and
            // only ':' gets encoded, so an "://" denylist check never sees it.
            final String validated = safeNextPage( nextPage );
            res.sendRedirect( validated.equals( nextPage ) ? TextUtil.urlEncodeUTF8( validated ) : validated );
        }
    }

    String getContentDisposition( final Attachment att, final String mimeType ) {
        // Inline ONLY for an allowlist of demonstrably non-active types and only when
        // the attachment is not force-download. Anything else — including SVG, XHTML,
        // HTML, XML and any unknown/octet-stream type — is served as a download.
        final boolean inline = !attachmentManager.forceDownload( att.getFileName() )
                && AttachmentContentTypes.isInlineSafeType( mimeType );
        final String base = inline ? "inline; filename=\"" : "attachment; filename=\"";
        return base + quoteForHeader( att.getFileName() ) + "\";";
    }

    /** Makes a file name safe inside an RFC 6266 quoted-string: control characters dropped, {@code "} and {@code \} escaped. */
    private static String quoteForHeader( final String fileName ) {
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

    void sendError( final HttpServletResponse res, final String message ) throws IOException {
        try {
            res.sendError( HttpServletResponse.SC_INTERNAL_SERVER_ERROR, message );
        } catch( final IllegalStateException e ) {
            LOG.debug( "sendError: response already committed — cannot send error '{}'", message );
        }
    }

    /**
     * Grabs mime/multipart data and stores it into the temporary area.
     * Uses other parameters to determine which name to store as.
     *
     * <p>The input to this servlet is generated by an HTML FORM with
     * two parts. The first, named 'page', is the WikiName identifier
     * for the parent file. The second, named 'content', is the binary
     * content of the file.
     *
     */
    @Override
    public void doPost( final HttpServletRequest req, final HttpServletResponse res ) throws IOException {
        try {
            final String nextPage = upload( req );
            req.getSession().removeAttribute("msg");
            res.sendRedirect( nextPage );
        } catch( final RedirectException e ) {
            final Session session = findSession( req );
            session.addMessage( e.getMessage() );

            req.getSession().setAttribute("msg", e.getMessage());
            res.sendRedirect( e.getRedirect() );
        }
    }

    /**
     *  Returns {@code nextPage} when it is a safe same-origin redirect target, otherwise the
     *  wiki error page. See {@link RedirectTargets#validateNextPage}.
     */
    private String safeNextPage( final String nextPage ) {
        return RedirectTargets.validateNextPage(
            nextPage, engine.getURL( ContextEnum.WIKI_ERROR.getRequestContext(), "", null ) );
    }

    /**
     *  Uploads a specific mime multipart input set, intercepts exceptions.
     *
     *  @param req The servlet request
     *  @return The page to which we should go next.
     *  @throws RedirectException If there's an error and a redirection is needed
     *  @throws IOException If upload fails
     */
    protected String upload( final HttpServletRequest req ) throws RedirectException, IOException {
        final String msg;
        final String attName = "(unknown)";
        final String errorPage = engine.getURL( ContextEnum.WIKI_ERROR.getRequestContext(), "", null ); // If something bad happened, Upload should be able to take care of most stuff
        String nextPage = errorPage;
        final String progressId = req.getParameter( "progressid" );
        List<FileItem> items = List.of();

        // Check that we have a file upload request
        if( !JakartaServletFileUpload.isMultipartContent(req) ) {
            throw new RedirectException( "Not a file upload", errorPage );
        }

        try {
            final FileItemFactory factory = DiskFileItemFactory.builder().get();

            // Create the context _before_ Multipart operations, otherwise strict servlet containers may fail when setting encoding.
            final Context context = createContext( req, ContextEnum.PAGE_ATTACH.getRequestContext() );
            final UploadListener pl = new UploadListener();

            progressManager.startProgress( pl, progressId );

            @SuppressWarnings( { "rawtypes", "PMD.UseDiamondOperator" } ) // JakartaServletFileUpload's self-typed generic params make parameterizing here awkward at the call sites below.
            final JakartaServletFileUpload upload = new JakartaServletFileUpload( factory );
            upload.setHeaderCharset(StandardCharsets.UTF_8);
            if( !context.hasAdminPermissions() ) {
                upload.setMaxFileSize( uploadPolicy.maxSize() );
            }
            upload.setProgressListener( pl );
            items = upload.parseRequest( req );

            final UploadFormData form = UploadFormParser.parse( items );
            if ( form.nextPage() != null ) {
                nextPage = safeNextPage( form.nextPage() );
            }

            if( form.fileItems().isEmpty() ) {
                throw new RedirectException( "Broken file upload", errorPage );

            } else {
                for( final FileItem actualFile : form.fileItems() ) {
                    final String filename = actualFile.getName();
                    final long   fileSize = actualFile.getSize();
                    try( InputStream in  = actualFile.getInputStream() ) {
                        executeUpload( context, in, filename, nextPage, form.wikipage(), form.changeNote(), fileSize );
                    }
                }
            }

        } catch( final ProviderException e ) {
            msg = "Upload failed because the provider failed: "+e.getMessage();
            LOG.warn( "{} (attachment: {})", msg, attName, e );

            throw new IOException( msg, e );
        } catch( final FileUploadException e ) {
            // Show the submit page again, but with a bit more intimidating output.
            msg = "Upload failure: " + e.getMessage();
            LOG.warn( "{} (attachment: {})", msg, attName, e );

            throw new IOException( msg, e );
        } catch( final IOException e ) {
            // Show the submit page again, but with a bit more intimidating output.
            msg = "Upload failure: " + e.getMessage();
            LOG.warn( "{} (attachment: {})", msg, attName, e );

            throw e;
        } finally {
            progressManager.stopProgress( progressId );
            deleteSpooledItems( items );
        }

        return nextPage;
    }

    /**
     * Removes the temp files Commons FileUpload spooled to disk for large parts. The attachment provider keeps its own
     * copy once stored, so the spool file is never needed after the request, whether the store succeeded or failed.
     */
    private static void deleteSpooledItems( final List<FileItem> items ) {
        for( final FileItem item : items ) {
            try {
                item.delete();
            } catch( final IOException e ) {
                LOG.warn( "Could not delete spooled upload temp file for item '{}': {}", item.getFieldName(), e.getMessage(), e );
            }
        }
    }

    /**
     *
     * @param context the wiki context
     * @param data the input stream data
     * @param filename the name of the file to upload
     * @param errorPage the place to which you want to get a redirection
     * @param parentPage the page to which the file should be attached
     * @param changenote The change note
     * @param contentLength The content length
     * @return <code>true</code> if upload results in the creation of a new page;
     * <code>false</code> otherwise
     * @throws RedirectException If the content needs to be redirected
     * @throws IOException       If there is a problem in the upload.
     * @throws ProviderException If there is a problem in the backend.
     */
    protected boolean executeUpload( final Context context, final InputStream data,
                                     final String filename, final String errorPage,
                                     final String parentPage, final String changenote,
                                     final long contentLength )
            throws RedirectException, IOException, ProviderException {
        // Order matters: name validation, then the size/type policy, then the stream check, then the permission
        // check, so that the first failing check decides which redirect message the user sees.
        final String validName = validateUploadFileName( context, filename, errorPage );

        // The upload has already been received by the time these checks run: the redirect target
        // is only known once the multipart form has been parsed.
        enforceUploadPolicy( context, validName, contentLength, errorPage );

        final String author = AuthorKeys.authorKeyFor( context.getWikiSession() );

        LOG.debug("file={}", validName);

        if( data == null ) {
            LOG.error("File could not be opened.");
            throw new RedirectException("File could not be opened.", errorPage);
        }

        //  Check whether we already have this kind of page. If the "page" parameter already defines an attachment
        //  name for an update, then we just use that file. Otherwise, we create a new attachment, and use the
        //  filename given.  Incidentally, this will also mean that if the user uploads a file with the exact
        //  same name than some other previous attachment, then that attachment gains a new version.
        Attachment att = attachmentManager.getAttachmentInfo( context.getPage().getName() );
        final boolean created = ( att == null );
        if( created ) {
            att = new com.wikantik.attachment.Attachment( engine, parentPage, validName );
        }
        att.setSize( contentLength );

        //  Check if we're allowed to do this?
        final Permission permission = PermissionFactory.getPagePermission( att, "upload" );
        if( !authorizationManager.checkPermission( context.getWikiSession(), permission ) ) {
            throw new RedirectException( "No permission to upload a file", errorPage );
        }

        if( author != null ) {
            att.setAuthor( author );
        }
        if( changenote != null && !changenote.isEmpty() ) {
            att.setAttribute( Page.CHANGENOTE, changenote );
        }

        try {
            attachmentManager.storeAttachment( att, data );
        } catch( final ProviderException pe ) {
            // this is a kludge, the exception that is caught here contains the i18n key
            // here we have the context available, so we can internationalize it properly :
            throw new ProviderException( Preferences.getBundle( context, InternationalizationManager.CORE_BUNDLE ).getString( pe.getMessage() ), pe );
        }

        LOG.info( "User {} uploaded attachment to {} called {}, size {}", author, parentPage, validName, att.getSize() );

        return created;
    }

    /**
     * Validates the uploaded file name, translating the validator's i18n key into a localized redirect message.
     */
    private static String validateUploadFileName( final Context context, final String filename, final String errorPage )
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
    private void enforceUploadPolicy( final Context context, final String filename, final long contentLength,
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
     *  Provides tracking for upload progress.
     *
     */
    private static final class UploadListener extends ProgressItem implements ProgressListener {
        public long currentBytes;
        public long totalBytes;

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


