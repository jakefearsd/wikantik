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
package com.wikantik.pagegraph.references;

import com.wikantik.api.core.Attachment;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.providers.PageProvider;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The two ways {@link DefaultReferenceManager} fills its index from page text: the startup load (warm from the
 * snapshot, or a cold rebuild when there is none) and the rescan of pages with native {@code [[ ]]} links. Both are
 * long, page-by-page passes; this class holds them so the manager is the index's owner and event listener, not also
 * its loader.
 * <p>
 * It owns no state and no lock. Every write goes back through the owning manager's package-private methods, which take
 * the manager's monitor; {@link #rescanPage} takes that same monitor to make its check-then-write atomic, as it did
 * inside the manager. Logs under the manager's logger name.
 */
final class ReferenceScan {

    private static final Logger LOG = LogManager.getLogger( DefaultReferenceManager.class );

    private final DefaultReferenceManager owner;
    private final PageManager pageManager;
    private final AttachmentManager attachmentManager;
    private final ReferenceIndex index;

    /** Set when a rescan was requested before the manager finished initialising; {@code initialize} then runs it. */
    private volatile boolean nativeRescanPending;

    ReferenceScan( final DefaultReferenceManager owner,
                   final PageManager pageManager,
                   final AttachmentManager attachmentManager,
                   final ReferenceIndex index ) {
        this.owner = owner;
        this.pageManager = pageManager;
        this.attachmentManager = attachmentManager;
        this.index = index;
    }

    /**
     *  {@link #updatePageReferences} for the start-up scan: a page whose text cannot be read is left out with a warning,
     *  so one unreadable page file does not stop the reference manager starting (BH-A1).
     */
    private void updatePageReferencesOrSkip( final Page page ) {
        try {
            updatePageReferences( page );
        } catch( final ProviderException e ) {
            LOG.warn( "References of page {} were not scanned: its text cannot be read: {}", page.getName(), e.getMessage() );
        }
    }

    /**
     *  Does a full reference update.  Does not sync; assumes that you do it afterwards.
     */
    void updatePageReferences( final Page page ) throws ProviderException {
        final String content = pageManager.getPageText( page.getName(), PageProvider.LATEST_VERSION );
        final Collection< String > links = owner.scanWikiLinks( page, content );
        final var res = new TreeSet<>( links );
        final List< Attachment > attachments = attachmentManager.listAttachments( page );
        for( final Attachment att : attachments ) {
            res.add( att.getName() );
        }

        // Under the manager's monitor like every update, but not published: load() publishes once at its end.
        synchronized ( owner ) {
            index.update( page.getName(), res );
        }
    }

    /**
     * Fills the index for {@code pages}: from the on-disk snapshot when one is usable, otherwise by scanning every page.
     *
     * @throws ProviderException If reading of pages fails during a cold rebuild.
     */
    void load( final Collection< Page > pages ) throws ProviderException {
        try {
            loadUnpublished( pages );
        } finally {
            // The per-page updates below do not publish; readers get the finished index once.
            synchronized ( owner ) {
                index.publish();
            }
        }
    }

    private void loadUnpublished( final Collection< Page > pages ) throws ProviderException {
        //  First, try to serialize old data from disk.  If that fails, we'll go and update the entire reference lists (which'll take time)
        try {
            //  Unserialize things.  The loop below cannot be combined with the other loop below, simply because
            //  engine.getPage() has side effects such as loading initializing the user databases, which in turn want all
            //  the pages to be read already...
            //
            //  Yes, this is a kludge.  We know.  Will be fixed.
            final ReferenceSnapshotStore.Snapshot snapshot = owner.snapshotStore().load()
                    .orElseThrow( () -> new IOException( "no usable reference snapshot" ) );
            owner.adopt( snapshot );
            final long saved = snapshot.savedAt();

            for( final Page page : pages ) {
                owner.unserializeAttrsFromDisk( page );
            }

            //  Runtime writes of the database are coalesced, so the snapshot may predate the deletion of a page.
            //  Changed pages are refreshed below by their modification time; pages that are gone are dropped here.
            owner.dropVanishedReferrers( pages );

            //  Now we must check if any of the pages have been changed while we were in the electronic la-la-land,
            //  and update the references for them. Also add any new pages that weren't in the serialized data.
            for( final Page page : pages ) {
                if( !( page instanceof Attachment ) ) {
                    // Refresh with the latest copy
                    final Page wp = pageManager.getPage( page.getName() );

                    if( wp.getLastModified() == null ) {
                        LOG.fatal( "Provider returns null lastModified.  Please submit a bug report." );
                    } else if( wp.getLastModified().getTime() > saved ) {
                        updatePageReferencesOrSkip( wp );
                    }

                    // Ensure page exists in referredBy even if it has no inbound references
                    // This is needed for findUnreferenced() to work correctly for new pages
                    if( !index.hasReferredByKey( page.getName() ) ) {
                        index.putEmptyReferredBy( page.getName() );
                        updatePageReferencesOrSkip( wp );
                    }
                }
            }

        } catch( final Exception e ) {
            LOG.info( "Unable to unserialize old refmgr information, rebuilding database: {}", e.getMessage() );
            owner.buildKeyLists( pages );

            // Scan the existing pages from disk and update references in the manager.
            for( final Page page : pages ) {
                // We cannot build a reference list from the contents of attachments, so we skip them.
                if( !( page instanceof Attachment ) ) {
                    updatePageReferencesOrSkip( page );
                    owner.serializeAttrsToDisk( page );
                }
            }

            // The snapshot file is written from the published view, so publish the scanned index first: otherwise
            // the file would hold the empty key lists buildKeyLists published, with savedAt = now.
            synchronized ( owner ) {
                index.publish();
            }
            owner.snapshotStore().saveNow();
        }
    }

    /**
     * Runs the native-link rescan now when the manager is initialised, otherwise leaves a flag for
     * {@link #rescanIfPending} to find at the end of {@code initialize}.
     */
    void rescanWhenReady( final AtomicBoolean initialized ) {
        if ( !initialized.get() ) {
            nativeRescanPending = true;
            if ( !initialized.get() ) {
                return; // initialize() will see the flag
            }
            // initialize() finished between the two checks and may have missed the flag: run now
        }
        nativeRescanPending = false;
        rescanNativeWikiLinks();
    }

    /** Called at the end of {@code initialize}: runs the rescan that was requested while it was still scanning. */
    void rescanIfPending( final AtomicBoolean initialized ) {
        if ( nativeRescanPending ) {
            rescanWhenReady( initialized );
        }
    }

    /** Re-scans every page that may contain a native link, then writes the snapshot once if any page changed. */
    void rescanNativeWikiLinks() {
        int rescanned = 0;
        try {
            for ( final Page page : pageManager.getAllPages() ) {
                if ( rescanPage( page ) ) {
                    rescanned++;
                }
            }
        } catch ( final ProviderException | RuntimeException e ) {
            LOG.warn( "Native wikilink rescan stopped after {} pages: {}", rescanned, e.getMessage(), e );
        }
        if ( rescanned > 0 ) {
            owner.snapshotStore().saveNow(); // once for the whole pass, not per page
        }
        LOG.info( "Native wikilink rescan refreshed references for {} pages", rescanned );
    }

    /**
     * Refreshes one page's references from its current text. A page saved while the pass was running is skipped
     * (its save already recorded newer references, which an older scan must not overwrite).
     */
    private boolean rescanPage( final Page page ) {
        final String text = pageManager.getPureText( page.getName(), PageProvider.LATEST_VERSION );
        if ( text == null || !text.contains( "[[" ) ) {
            return false;
        }
        final Collection< String > links = owner.scanWikiLinks( page, text );
        // Check and write atomically: a save's post-save update landing between them would be overwritten.
        synchronized( owner ) {
            final Page current = pageManager.getPage( page.getName() );
            if ( current == null || !Objects.equals( current.getLastModified(), page.getLastModified() ) ) {
                return false;
            }
            owner.internalUpdateReferences( page.getName(), links );
            return true;
        }
    }
}
