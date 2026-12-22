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

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.api.core.Attachment;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.NoRequiredPropertyException;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.providers.AttachmentProvider;
import com.wikantik.api.spi.Wiki;
import com.wikantik.cache.CachingManager;
import com.wikantik.page.subsystem.PageSubsystemBridge;
import com.wikantik.pagegraph.subsystem.PageGraphSubsystemBridge;
import com.wikantik.parser.MarkupParser;
import com.wikantik.search.subsystem.SearchSubsystemBridge;
import com.wikantik.util.ClassUtil;
import com.wikantik.util.TextUtil;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Properties;


/**
 *  Default implementation for {@link AttachmentManager}.
 *
 * {@inheritDoc}
 *
 *  @since 1.9.28
 */
public class DefaultAttachmentManager implements com.wikantik.api.managers.AttachmentManager {

    /** Lower-cased file-name suffixes (or {@code *}) of attachments that are never shown inline; see {@link #forceDownload}. */
    private final String[] forceDownloadPatterns;

    private static final Logger LOG = LogManager.getLogger( DefaultAttachmentManager.class );
    private AttachmentProvider provider;
    private final Engine engine;
    private final CachingManager cachingManager;

    /**
     *  Creates a new AttachmentManager.  Note that creation will never fail, but it's quite likely that attachments do not function.
     *  <p><strong>DO NOT CREATE</strong> an AttachmentManager on your own, unless you really know what you're doing. Just use
     *  Wikiengine.getManager( AttachmentManager.class ) if you're making a module for JSPWiki.
     *
     *  @param engine The wikiengine that owns this attachment manager.
     *  @param props A list of properties from which the AttachmentManager will seek its configuration. Typically, this is the "wikantik.properties".
     */
    public DefaultAttachmentManager( final Engine engine, final Properties props ) {
        this.engine = engine;
        cachingManager = com.wikantik.core.subsystem.CoreSubsystemBridge.fromLegacyEngine( engine ).cachingManager();
        final String forceDownload = TextUtil.getStringProperty( props, PROP_FORCEDOWNLOAD, null );
        forceDownloadPatterns = StringUtils.isNotEmpty( forceDownload )
                ? forceDownload.toLowerCase( Locale.ROOT ).split( "\\s" )
                : new String[ 0 ];

        final String classname;
        if( cachingManager.enabled( CachingManager.CACHE_ATTACHMENTS_DYNAMIC ) ) {
            classname = "com.wikantik.providers.CachingAttachmentProvider";
        } else {
            classname = TextUtil.getRequiredProperty( props, PROP_PROVIDER, "wikantik.attachmentProvider" );
        }

        //  If no class defined, then will just simply fail.
        if( classname == null ) {
            LOG.info( "No attachment provider defined - disabling attachment support." );
            return;
        }

        //  Create and initialize the provider.
        try {
            provider = ClassUtil.buildInstance( "com.wikantik.providers", classname );
            provider.initialize( this.engine, props );
        } catch( final ReflectiveOperationException e ) {
            LOG.error( "Attachment provider class could not be instantiated", e );
        } catch( final NoRequiredPropertyException e ) {
            LOG.error( "Attachment provider did not find a property that it needed: {}", e.getMessage(), e );
            provider = null; // No, it did not work.
        } catch( final IOException e ) {
            LOG.error( "Attachment provider reports IO error", e );
            provider = null;
        }
    }

    /** {@inheritDoc} */
    @Override
    public boolean attachmentsEnabled() {
        return provider != null;
    }

    /** {@inheritDoc} */
    @Override
    public String getAttachmentInfoName( final Context context, final String attachmentname ) {
        final Attachment att;
        try {
            att = getAttachmentInfo( context, attachmentname );
        } catch( final ProviderException e ) {
            LOG.warn( "Finding attachments failed: ", e );
            return null;
        }

        if( att != null ) {
            return att.getName();
        } else if( attachmentname.indexOf( '/' ) != -1 ) {
            return attachmentname;
        }

        return null;
    }

    /** {@inheritDoc} */
    @Override
    public Attachment getAttachmentInfo( final Context context, String attachmentname, final int version ) throws ProviderException {
        if( provider == null ) {
            return null;
        }

        Page currentPage = null;

        if( context != null ) {
            currentPage = context.getPage();
        }

        //  Figure out the parent page of this attachment.  If we can't find it, we'll assume this refers directly to the attachment.
        final int cutpt = attachmentname.lastIndexOf( '/' );
        if( cutpt != -1 ) {
            String parentPage = attachmentname.substring( 0, cutpt );
            parentPage = MarkupParser.cleanLink( parentPage );
            attachmentname = attachmentname.substring( cutpt + 1 );

            // If we for some reason have an empty parent page name; this can't be an attachment
            if( parentPage.isEmpty() ) {
                return null;
            }

            currentPage = PageSubsystemBridge.fromLegacyEngine( engine ).pages().getPage( parentPage );

            // Go check for legacy name
            // Ad hoc legacy-name resolution (not via CommandResolver); assumes the legacy charset is a subset of the allowed set.
            if( currentPage == null ) {
                currentPage = PageSubsystemBridge.fromLegacyEngine( engine ).pages().getPage( MarkupParser.wikifyLink( parentPage ) );
            }
        }

        //  If the page cannot be determined, we cannot possibly find the attachments.
        if( currentPage == null || currentPage.getName().isEmpty() ) {
            return null;
        }

        //  Finally, figure out whether this is a real attachment or a generated attachment.
        Attachment att = getDynamicAttachment( currentPage.getName() + "/" + attachmentname );
        if( att == null ) {
            att = provider.getAttachmentInfo( currentPage, attachmentname, version );
        }

        return att;
    }

    /** {@inheritDoc} */
    @Override
    public List< Attachment > listAttachments( final Page wikipage ) throws ProviderException {
        if( provider == null ) {
            return new ArrayList<>();
        }

        final List< Attachment > atts = new ArrayList<>( provider.listAttachments( wikipage ) );
        atts.sort( Comparator.comparing( Attachment::getName, PageSubsystemBridge.fromLegacyEngine( engine ).pages().getPageSorter() ) );

        return atts;
    }

    /** {@inheritDoc} */
    @Override
    public boolean forceDownload( String name ) {
        if( name == null || name.isEmpty() ) {
            return false;
        }

        name = name.toLowerCase( Locale.ROOT );
        if( name.indexOf( '.' ) == -1 ) {
            return true;  // force download on attachments without extension or type indication
        }

        for( final String forceDownloadPattern : forceDownloadPatterns ) {
            if( ( name.endsWith( forceDownloadPattern ) && !forceDownloadPattern.isEmpty() ) || "*".equals( forceDownloadPattern ) ) {
                return true;
            }
        }

        return false;
    }

    /** {@inheritDoc} */
    @Override
    public InputStream getAttachmentStream( final Context ctx, final Attachment att ) throws ProviderException, IOException {
        if( provider == null ) {
            return null;
        }

        if( att instanceof com.wikantik.api.attachment.DynamicAttachment dynamicAtt ) {
            return dynamicAtt.getProvider().getAttachmentData( ctx, att );
        }

        return provider.getAttachmentData( att );
    }

    /** {@inheritDoc} */
    @Override
    public void storeDynamicAttachment( final Context ctx, final com.wikantik.api.attachment.DynamicAttachment att ) {
        cachingManager.put( CachingManager.CACHE_ATTACHMENTS_DYNAMIC, att.getName(), att );
    }

    /** {@inheritDoc} */
    @Override
    public com.wikantik.api.attachment.DynamicAttachment getDynamicAttachment( final String name ) {
        return cachingManager.get( CachingManager.CACHE_ATTACHMENTS_DYNAMIC, name, () -> null );
    }

    /** {@inheritDoc} */
    @Override
    public void storeAttachment( final Attachment att, final InputStream in ) throws IOException, ProviderException {
        // Defense at the chokepoint. EVERY upload route funnels through here, but
        // only the legacy /attach servlet and the REST `name`-field route sanitize
        // the filename before building the Attachment. The REST originalFileName
        // fallback (AttachmentResource) and POST /api/ingest do NOT, so a filename
        // such as "../../../usr/local/tomcat/webapps/ROOT/x.jsp" reaches
        // BasicAttachmentProvider, whose mangleName (TextUtil.urlEncode) passes '/'
        // through UNENCODED — arbitrary file write as the container user, i.e. a
        // JSP-drop RCE. Validate at the one point all routes share, so none can
        // bypass it, and reject rather than rewrite: att.getName() was already
        // built from this filename, so silently rewriting it would desync the two.
        rejectUnsafeAttachmentName( att.getFileName() );

        if( provider == null ) {
            return;
        }

        // Checks if the actual, real page exists without any modifications or aliases. We cannot store an attachment to a non-existent page.
        if( !PageSubsystemBridge.fromLegacyEngine( engine ).pages().pageExists( att.getParentName() ) ) {
            // the caller should catch the exception and use the exception text as an i18n key
            throw new ProviderException( "attach.parent.not.exist" );
        }

        provider.putAttachmentData( att, in );
        PageGraphSubsystemBridge.fromLegacyEngine( engine ).referenceManager().updateReferences( att.getName(), new ArrayList<>() );

        final Page parent = Wiki.contents().page( engine, att.getParentName() );
        PageGraphSubsystemBridge.fromLegacyEngine( engine ).referenceManager().updateReferences( parent );
        SearchSubsystemBridge.fromLegacyEngine( engine ).searchManager().reindexPage( att );
        evictRenderCaches( att );
    }

    /** Attachment existence is baked into cached HTML: evict the parent page and every page linking to the file. */
    private void evictRenderCaches( final Attachment att ) {
        final com.wikantik.render.RenderingManager rm =
                com.wikantik.render.subsystem.RenderingSubsystemBridge.fromLegacyEngine( engine ).renderingManager();
        if( rm != null ) {
            rm.evictRenderCacheAndReferrers( att.getParentName() );
            rm.evictRenderCacheAndReferrers( att.getName() );
        }
    }

    /** {@inheritDoc} */
    @Override
    public List< Attachment > getVersionHistory( final String attachmentName ) throws ProviderException {
        if( provider == null ) {
            return List.of();
        }

        final Attachment att = getAttachmentInfo( null, attachmentName );
        if( att != null ) {
            return provider.getVersionHistory( att );
        }

        return List.of();
    }

    /** {@inheritDoc} */
    @Override
    public Collection< Attachment > getAllAttachments() throws ProviderException {
        return getAllAttachmentsSince( new Date( 0L ) );
    }

    /** {@inheritDoc} */
    @Override
    public Collection< Attachment > getAllAttachmentsSince( final Date since ) throws ProviderException {
        if( attachmentsEnabled() ) {
            return provider.listAllChanged( since );
        }

        return new ArrayList<>();
    }

    /** {@inheritDoc} */
    @Override
    public AttachmentProvider getCurrentProvider() {
        return provider;
    }

    /** {@inheritDoc} */
    @Override
    public void deleteVersion( final Attachment att ) throws ProviderException {
        if( provider == null ) {
            return;
        }

        provider.deleteVersion( att );
        // The newest version may just have changed: same follow-up as storeAttachment, or readers and search keep the removed content.
        SearchSubsystemBridge.fromLegacyEngine( engine ).searchManager().reindexPage( att );
        evictRenderCaches( att );
    }

    /** {@inheritDoc} */
    @Override
    // Note: deletion does not fire a WikiEvent.
    public void deleteAttachment( final Attachment att ) throws ProviderException {
        if( provider == null ) {
            return;
        }

        provider.deleteAttachment( att );
        SearchSubsystemBridge.fromLegacyEngine( engine ).searchManager().pageRemoved( att );
        evictRenderCaches( att ); // before clearPageEntries forgets who referred to the attachment
        PageGraphSubsystemBridge.fromLegacyEngine( engine ).referenceManager().clearPageEntries( att.getName() );
    }

    /**
     * Rejects an attachment filename that a path-building provider cannot be
     * trusted to neutralise: one carrying a path separator or NUL (traversal), or
     * a blocked active-content extension. This is the last line before the bytes
     * hit the filesystem, and it is deliberately a REJECT, not a sanitise — a
     * legitimate upload has already had its name validated upstream (the
     * {@code Attachment}'s {@code name} is {@code parent + "/" + fileName}, so
     * rewriting the filename here would leave {@code getName()} pointing at a
     * different file). A separator- or NUL-bearing filename is never legitimate.
     */
    private static void rejectUnsafeAttachmentName( final String fileName ) throws ProviderException {
        if ( fileName == null || fileName.isBlank() ) {
            throw new ProviderException( "attach.empty.file" );
        }
        if ( fileName.indexOf( '/' ) >= 0 || fileName.indexOf( '\\' ) >= 0 || fileName.indexOf( '\0' ) >= 0 ) {
            LOG.warn( "Rejected attachment with a path separator in its name: '{}'", fileName );
            throw new ProviderException( "attach.invalid.filename" );
        }
        final int dot = fileName.lastIndexOf( '.' );
        if ( dot >= 0 && dot < fileName.length() - 1 ) {
            final String ext = fileName.substring( dot + 1 ).toLowerCase( Locale.ROOT );
            if ( com.wikantik.api.managers.AttachmentManager.BLOCKED_UPLOAD_EXTENSIONS.contains( ext ) ) {
                LOG.warn( "Rejected attachment with a blocked active-content extension '.{}': '{}'", ext, fileName );
                throw new ProviderException( "attach.unwanted.file" );
            }
        }
    }

}
