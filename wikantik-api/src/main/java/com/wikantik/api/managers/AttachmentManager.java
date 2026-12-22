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
package com.wikantik.api.managers;

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import com.wikantik.api.attachment.DynamicAttachment;
import com.wikantik.api.core.Attachment;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.api.providers.AttachmentProvider;
import com.wikantik.api.providers.WikiProvider;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;


/**
 *  Provides facilities for handling attachments.  All attachment handling goes through this class.
 *  <p>
 *  The AttachmentManager provides a facade towards the current WikiAttachmentProvider that is in use.
 *  It is created by the Engine as a singleton object, and can be requested through the Engine.
 *
 *  <p>This interface lives in wikantik-api so that modules like wikantik-mcp
 *  can depend on the contract without depending on wikantik-main's
 *  implementation.
 *
 *  @since 1.9.28
 */
public interface AttachmentManager {

    /** The property name for defining the attachment provider class name. */
    String PROP_PROVIDER = "wikantik.attachment.provider";


    /** The maximum size of attachments that can be uploaded, in bytes. Blank means no limit. */
    String PROP_MAXSIZE  = "wikantik.attachment.maxsize";

    /** A space-separated list of file suffixes (such as {@code .png}) which can be uploaded. Blank allows all. */
    String PROP_ALLOWEDEXTENSIONS = "wikantik.attachment.allowed";

    /** A space-separated list of file suffixes (such as {@code .exe}) which cannot be uploaded */
    String PROP_FORBIDDENEXTENSIONS = "wikantik.attachment.forbidden";

    /** A space-separated list of file suffixes which will never open in the browser; {@code *} means every attachment. */
    String PROP_FORCEDOWNLOAD = "wikantik.attachment.forceDownload";

    /**
     *  Returns true, if attachments are enabled and running.
     *
     *  @return A boolean value indicating whether attachment functionality is enabled.
     */
    boolean attachmentsEnabled();

    /**
     *  Gets info on a particular attachment, latest version.
     *
     *  @param name A full attachment name, <em>parentPage/fileName</em>.
     *  @return Attachment, or null, if no such attachment exists.
     *  @throws ProviderException If something goes wrong.
     */
    default Attachment getAttachmentInfo( final String name ) throws ProviderException {
        return getAttachmentInfo( name, WikiProvider.LATEST_VERSION );
    }

    /**
     *  Gets info on a particular attachment with the given version.
     *
     *  @param name A full attachment name, <em>parentPage/fileName</em>; null gives null.
     *  @param version A version number, or {@link WikiProvider#LATEST_VERSION}.
     *  @return Attachment, or null, if no such attachment or version exists, or attachments are disabled.
     *  @throws ProviderException If something goes wrong.
     */

    default Attachment getAttachmentInfo( final String name, final int version ) throws ProviderException {
        if( name == null ) {
            return null;
        }

        return getAttachmentInfo( null, name, version );
    }

    /**
     *  Finds an attachment from the context and attachment name: a name containing a slash is a full name, otherwise the
     *  attachment is looked up on the context's page. Dynamic attachments are found as well.
     *
     *  @param context The current WikiContext; may be null if the name is a full name
     *  @param attachmentname The file name of the attachment, or its full name.
     *  @return Attachment, or null, if no such attachment exists.
     *  @throws ProviderException If something goes wrong.
     */
    default Attachment getAttachmentInfo( final Context context, final String attachmentname ) throws ProviderException {
        return getAttachmentInfo( context, attachmentname, WikiProvider.LATEST_VERSION );
    }

    /**
     *  Finds an attachment from the context and attachment name, as {@link #getAttachmentInfo(Context, String)}, in a given version.
     *
     *  @param context The current WikiContext; may be null if the name is a full name
     *  @param attachmentname The file name of the attachment, or its full name.
     *  @param version A particular version, or {@link WikiProvider#LATEST_VERSION}.
     *  @return Attachment, or null, if no such attachment or version exists, or attachments are disabled.
     *  @throws ProviderException If something goes wrong.
     */
    Attachment getAttachmentInfo( Context context, String attachmentname, int version ) throws ProviderException;

    /**
     *  Figures out the full attachment name from the context and attachment name.
     *
     *  @param context The current WikiContext
     *  @param attachmentname The file name of the attachment.
     *  @return The full name of the attachment; a name that already contains a slash is returned as given even when no such
     *          attachment exists. Null if it cannot be resolved or the provider fails (logged).
     */
    String getAttachmentInfoName( Context context, String attachmentname );

    /**
     *  Returns the list of attachments associated with a given wiki page. If there are no attachments, returns an empty Collection.
     *
     *  @param wikipage The wiki page from which you are seeking attachments for.
     *  @return a new list of attachments sorted by name with the {@link PageManager#getPageSorter() page sorter}, which the
     *          caller may modify; empty when attachments are disabled.
     *  @throws ProviderException If there was something wrong in the backend.
     */
    List< Attachment > listAttachments( Page wikipage ) throws ProviderException;

    /**
     *  Returns true, if the page has any attachments at all.  This is a convenience method; a failure to list them
     *  is logged and counts as none.
     *
     *  @param wikipage The wiki page from which you are seeking attachments for.
     *  @return True, if the page has attachments, else false.
     */
    default boolean hasAttachments( final Page wikipage ) {
        try {
            return !listAttachments(wikipage).isEmpty();
        } catch( final Exception e ) {
            LogManager.getLogger( AttachmentManager.class ).info( e.getMessage(), e );
        }

        return false;
    }

    /**
     *  Check if attachment link should force a download instead of opening the attachment in the browser. The test is
     *  against the {@link #PROP_FORCEDOWNLOAD} suffixes; a name without any dot is always forced.
     *
     *  @param name  Name of attachment to be checked; null or empty is not forced
     *  @return true, if the attachment should be downloaded when clicking the link
     *  @since 2.11.0 M4
    */
    boolean forceDownload( String name );

    /**
     *  Finds a (real) attachment from the repository as an {@link InputStream}.
     *
     *  @param att Attachment
     *  @return An InputStream to read from. May return null, if attachments are disabled.
     *  @throws IOException If the stream cannot be opened
     *  @throws ProviderException If the backend fails due to some other reason.
     */
    default InputStream getAttachmentStream( final Attachment att ) throws IOException, ProviderException {
        return getAttachmentStream( null, att );
    }

    /**
     *  Returns an attachment stream using the particular WikiContext. This method should be used instead of
     *  {@link #getAttachmentStream(Attachment)}, since it also allows the DynamicAttachments to function.
     *
     *  @param ctx The Wiki Context; may be null for a real attachment
     *  @param att The Attachment to find
     *  @return An InputStream.  May return null, if attachments are disabled.  You must take care of closing it.
     *  @throws ProviderException If the backend fails due to some reason
     *  @throws IOException If the stream cannot be opened
     */
    InputStream getAttachmentStream( Context ctx, Attachment att ) throws ProviderException, IOException;

    /**
     *  Stores a dynamic attachment.  Unlike storeAttachment(), this just stores the attachment in the memory (a cache, so
     *  it may be evicted).
     *
     *  @param ctx A WikiContext
     *  @param att An attachment to store
     */
    void storeDynamicAttachment( Context ctx, DynamicAttachment att );

    /**
     *  Finds a DynamicAttachment.  Normally, you should just use {@link #getAttachmentInfo(String)} , since that will find also
     *  {@link DynamicAttachment}s.
     *
     *  @param name The name of the attachment to look for
     *  @return An Attachment, or null.
     *  @see #getAttachmentInfo(String)
     */
    DynamicAttachment getDynamicAttachment( String name );

    /**
     *  Stores an attachment that lives in the given file. If the attachment did not exist previously, this method will create it.
     *  If it did exist, it stores a new version.
     *
     *  @param att Attachment to store this under.
     *  @param source A file to read from.
     *
     *  @throws IOException If writing the attachment failed.
     *  @throws ProviderException If something else went wrong.
     */
    default void storeAttachment( final Attachment att, final File source ) throws IOException, ProviderException {
        try( InputStream in = Files.newInputStream( source.toPath() ) ) {
            storeAttachment( att, in );
        }
    }

    /**
     *  Stores an attachment directly from a stream. If the attachment did not exist previously, this method will create it.
     *  If it did exist, it stores a new version.
     *
     *  The file name is checked first and an unsafe one is refused. Nothing is stored when attachments are disabled. The
     *  attachment is then reindexed and the render caches of its page and its referrers are evicted.
     *
     *  @param att Attachment to store this under.
     *  @param in  InputStream from which the attachment contents will be read.
     *  @throws IOException If writing the attachment failed.
     *  @throws ProviderException If something else went wrong, including a missing parent page (message
     *          {@code attach.parent.not.exist}, an i18n key).
     */
    void storeAttachment( Attachment att, InputStream in ) throws IOException, ProviderException;

    /**
     *  Returns a list of versions of the attachment.
     *
     *  @param attachmentName A fully qualified name of the attachment.
     *
     *  @return A list of Attachments, newest version first; empty if the attachment is unknown or attachments are
     *          disabled. Never null.
     *  @throws ProviderException If the provider fails for some reason.
     */
    List< Attachment > getVersionHistory( String attachmentName ) throws ProviderException;

    /**
     *  Returns a collection of Attachments, containing each and every attachment that is in this Wiki.
     *
     *  @return A collection of attachments.  If attachments are disabled, will return an empty collection.
     *  @throws ProviderException If something went wrong with the backend
     */
    Collection< Attachment > getAllAttachments() throws ProviderException;

    /**
     *  Returns attachments changed since the given date.
     *
     *  @param since Only include attachments changed on or after this date.
     *  @return A collection of attachments.  If attachments are disabled, will return an empty collection.
     *  @throws ProviderException If something went wrong with the backend.
     */
    Collection< Attachment > getAllAttachmentsSince( Date since ) throws ProviderException;

    /**
     *  Returns the current attachment provider.
     *
     *  @return The current provider.  May be null, if attachments are disabled.
     */
    AttachmentProvider getCurrentProvider();

    /**
     *  Deletes the given attachment version.
     *
     *  @param att The attachment to delete
     *  @throws ProviderException If something goes wrong with the backend.
     */
    void deleteVersion( Attachment att ) throws ProviderException;

    /**
     *  Deletes all versions of the given attachment, removes it from the search index and forgets its references.
     *  Does nothing if attachments are disabled.
     *
     *  @param att The Attachment to delete.
     *  @throws ProviderException if something goes wrong with the backend.
     */
    void deleteAttachment( Attachment att ) throws ProviderException;

    /**
     *  Extensions that are forbidden on upload because they can execute
     *  server-side (JSP variants) or render as active content in a browser
     *  (HTML/SVG/XML), which would enable stored XSS against other wiki users.
     */
    Set< String > BLOCKED_UPLOAD_EXTENSIONS = Set.of(
            "jsp", "jspf", "jspx",
            "jhtml", "phtml", "shtml",
            "html", "htm", "xhtml", "svg"
    );

    /**
     *  Validates the filename and makes sure it is legal.  It keeps only the part after the last slash or backslash, trims
     *  it, strips trailing dots, and replaces {@code # ? " '} with underscores.
     *
     *  @param filename file name to validate.
     *  @return A validated name with annoying characters replaced.
     *  @throws WikiException If the filename is not legal. The message is an i18n key: {@code attach.empty.file} for a blank
     *          name, {@code attach.unwanted.file} for an extension in {@link #BLOCKED_UPLOAD_EXTENSIONS} (compared ignoring case).
     */
    static String validateFileName( String filename ) throws WikiException {
        if( filename == null || filename.isBlank() ) {
            LogManager.getLogger( AttachmentManager.class ).error( "Empty file name given." );

            // the caller should catch the exception and use the exception text as an i18n key
            throw new WikiException(  "attach.empty.file" );
        }

        //  Some browsers send the full path info with the filename, so we need
        //  to remove it here by simply splitting along slashes and then taking the path.
        final String[] splitpath = filename.split( "[/\\\\]" );
        if ( splitpath.length == 0 ) {
            // "/" or "\\" alone: String.split drops the trailing empty strings and leaves nothing to take.
            throw new WikiException( "attach.empty.file" );
        }
        filename = splitpath[splitpath.length-1];

        // Should help with IE 5.22 on OSX, and strip trailing dots that would
        // otherwise hide the real extension from our blocklist check.
        filename = filename.trim();
        while ( filename.endsWith( "." ) ) {
            filename = filename.substring( 0, filename.length() - 1 ).trim();
        }
        if ( filename.isEmpty() ) {
            throw new WikiException( "attach.empty.file" );
        }

        final int dot = filename.lastIndexOf( '.' );
        if ( dot >= 0 && dot < filename.length() - 1 ) {
            final String ext = filename.substring( dot + 1 ).toLowerCase( Locale.ROOT );
            if ( BLOCKED_UPLOAD_EXTENSIONS.contains( ext ) ) {
                LogManager.getLogger( AttachmentManager.class )
                          .info( "Attempt to upload a file with a blocked active-content extension '.{}'. " +
                                 "Such files can trigger stored XSS or server-side execution and are rejected.",
                                 ext );

                // the caller should catch the exception and use the exception text as an i18n key
                throw new WikiException(  "attach.unwanted.file"  );
            }
        }

        //  Remove any characters that might be a problem. Most importantly - characters that might stop processing of the URL.
        return StringUtils.replaceChars( filename, "#?\"'", "____" );
    }

}
