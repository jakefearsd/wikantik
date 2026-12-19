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

import org.apache.commons.lang3.time.StopWatch;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.filters.PageFilter;
import com.wikantik.api.providers.WikiProvider;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.event.WikiEvent;
import com.wikantik.event.WikiEventManager;
import com.wikantik.event.WikiPageEvent;
import com.wikantik.api.managers.PageManager;
import com.wikantik.page.subsystem.PageSubsystemBridge;
import com.wikantik.wikilink.WikiLinkResolver;
import com.wikantik.util.TextUtil;

import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/*
  BUGS

  - if a wikilink is added to a page, then removed, RefMan still thinks that the page refers to the wikilink page. Hm.

  - if a page is deleted, gets very confused.

  - Serialization causes page attributes to be missing, when InitializablePlugins are not executed properly.  Thus,
    serialization should really also mark whether a page is serializable or not...
 */


/*
   A word about synchronizing:

   I expect this object to be accessed in three situations:
   - when an Engine is created, and it scans its wikipages
   - when the Engine saves a page
   - when a JSP page accesses one of the Engine's ReferenceManagers to display a list of (un)referenced pages.

   So, access to this class is fairly rare, and usually triggered by user interaction. OTOH, the methods in this class use their storage
   objects intensively (and, sorry to say, in an unoptimized manner =). My deduction: using unsynchronized HashMaps etc. and syncing methods
   or code blocks is preferrable to using slow, synced storage objects. We don't have iterative code here, so I'm going to use synced
   methods for now.

   Please contact me if you notice problems with ReferenceManager, and especially with synchronization, or if you have suggestions about
   syncing.

   ebu@memecry.net
*/

/**
 *  Keeps track of wikipage references:
 *  <UL>
 *  <LI>What pages a given page refers to
 *  <LI>What pages refer to a given page
 *  </UL>
 *
 *  This is a quick'n'dirty approach without any finesse in storage and searching algorithms; we trust java.util.*.
 *  <P>
 *  This class contains two HashMaps, refersTo and referredBy. The first is indexed by WikiPage names and contains a Collection of all
 *  WikiPages the page refers to. (Multiple references are not counted, naturally.) The second is indexed by WikiPage names and contains
 *  a Set of all pages that refer to the indexing page. (Notice - the keys of both Maps should be kept in sync.)
 *  <P>
 *  When a page is added or edited, its references are parsed, a Collection is received, and we crudely replace anything previous with
 *  this new Collection. We then check each referenced page name and make sure they know they are referred to by the new page.
 *  <P>
 *  Based on this information, we can perform non-optimal searches for e.g. unreferenced pages, top ten lists, etc.
 *  <P>
 *  The owning class must take responsibility of filling in any pre-existing information, probably by loading each and every WikiPage
 *  and calling this class to update the references when created.
 *
 *  @since 1.6.1 (as of 2.11.0, moved to com.wikantik.pagegraph.references)
 */

// Note: this manager is Serializable; see deepHashCode() for change detection over its maps.
public class DefaultReferenceManager implements PageFilter, com.wikantik.api.managers.ReferenceManager, Serializable {

    protected transient Engine engine;

    /** The debounced on-disk snapshot of the index; see {@link ReferenceSnapshotStore}. */
    private final transient SnapshotHolder snapshots;

    /** Created on first use, so the engine's work directory is read when a snapshot is first needed, not at construction. */
    ReferenceSnapshotStore snapshotStore() {
        return snapshots.store();
    }

    /** Test seam: writes of the whole database so far (0 before the snapshot store exists). */
    int serializationCount() {
        return snapshots.writeCount();
    }

    /** Asks for a debounced write of the database; called without this manager's monitor held. */
    private void requestSnapshotSave() {
        snapshots.requestSave();
    }

    /**
     * Minimum spacing between two runtime writes of the whole reference database. A save, rename or delete marks the
     * database dirty and writes it only when the previous write is at least this old, so a burst (vault import, a
     * rename rewriting hundreds of referrers) writes a handful of times instead of once per page. The last pending
     * write is flushed by the next update after the interval or by {@link #destroy(Engine)}. A snapshot that lags is
     * safe: a warm start re-scans every page modified after the snapshot and drops pages that no longer exist.
     */
    static final long DEFAULT_SERIALIZE_INTERVAL_MS = 5_000L;

    /** Test seam: the minimum spacing between runtime writes (0 writes on every update). */
    void setSerializeIntervalMillis( final long millis ) {
        snapshots.setIntervalMillis( millis );
    }

    /** The refersTo / referredBy maps; every call into it is made under this manager's monitor, as before the split. */
    private final transient ReferenceIndex index;

    /** Reads, writes and deletes the per-page attribute files. */
    private final transient PageAttributeStore attributeStore;

    /** Extracts the page names a page's text links to. */
    private final transient WikiLinkScanner linkScanner;

    /** The startup load and the native-link rescan. */
    private final transient ReferenceScan scan;

    /** Tracks whether the ReferenceManager has completed its initial page scan. */
    private final AtomicBoolean initialized = new AtomicBoolean( false );

    private static final Logger LOG = LogManager.getLogger( DefaultReferenceManager.class);

    /**
     * We use this also a generic serialization id: the per-page attribute files carry it as their format version
     * (see {@link ReferenceSnapshotStore#FORMAT_VERSION} for what a bump does).
     */
    private static final long serialVersionUID = ReferenceSnapshotStore.FORMAT_VERSION;

    private final transient PageManager pageManager;
    private final transient AttachmentManager attachmentManager;

    /**
     *  Builds a new ReferenceManager with all dependencies injected directly.
     *  This is the preferred constructor for testability and is safe to use
     *  because ReferenceManager is initialized in Phase 8 (last), so all
     *  managers are already available.
     *
     *  @param newEngine The Engine to which this is managing references to.
     *  @param pageManager The page manager for page lookups.
     *  @param attachmentManager The attachment manager for attachment lookups.
     */
    public DefaultReferenceManager( final Engine newEngine,
                                    final PageManager pageManager,
                                    final AttachmentManager attachmentManager ) {
        this.engine = newEngine;
        this.pageManager = pageManager;
        this.attachmentManager = attachmentManager;
        final boolean matchEnglishPlurals = TextUtil.getBooleanProperty( newEngine.getWikiProperties(), Engine.PROP_MATCHPLURALS, false );
        index = new ReferenceIndex( pageManager, this::getFinalPageName, matchEnglishPlurals );
        attributeStore = new PageAttributeStore( () -> engine.getWorkDir() );
        linkScanner = new WikiLinkScanner( newEngine, attachmentManager );
        scan = new ReferenceScan( this, pageManager, attachmentManager, index );
        snapshots = new SnapshotHolder( this, () -> engine.getWorkDir(), this::currentSnapshot, DEFAULT_SERIALIZE_INTERVAL_MS );
    }

    /**
     * A copy of the index for the snapshot store, which serialises it while other threads keep updating. Taken from the
     * published immutable view, so {@code refersTo} and {@code referredBy} are the same moment, no monitor is taken (a
     * snapshot write never delays a save), and the write never walks a set being changed. The copies keep the live types ({@code HashMap} over the same entries, a
     * {@code TreeSet} per page), so the file's bytes are what serialising the live maps produced.
     */
    ReferenceSnapshotStore.Snapshot currentSnapshot() {
        return index.publishedSnapshot();
    }

    /**
     *  Builds a new ReferenceManager, resolving dependencies from the engine.
     *
     *  @param newEngine The Engine to which this is managing references to.
     */
    public DefaultReferenceManager( final Engine newEngine ) {
        this( newEngine,
              PageSubsystemBridge.fromLegacyEngine( newEngine ).pages(),
              PageSubsystemBridge.fromLegacyEngine( newEngine ).attachments() );
    }

    /**
     *  Initializes the entire reference manager with the initial set of pages from the collection.
     *
     *  @param pages A collection of all pages you want to be included in the reference count.
     *  @since 2.2
     *  @throws ProviderException If reading of pages fails.
     */
    @Override
    public void initialize( final Collection< Page > pages ) throws ProviderException {
        LOG.debug( "Initializing new ReferenceManager with {} initial pages.", pages.size() );
        final StopWatch sw = new StopWatch();
        sw.start();
        LOG.info( "Starting cross reference scan of WikiPages" );

        scan.load( pages );

        initialized.set( true );
        sw.stop();
        LOG.info( "Cross reference scan done in {} - ReferenceManager is now ready", sw );

        WikiEventManager.addWikiEventListener( pageManager, this );
        scan.rescanIfPending( initialized );
    }

    /** Removes the outbound references of every snapshot page that is not among {@code pages} (deleted meanwhile). */
    synchronized void dropVanishedReferrers( final Collection< Page > pages ) {
        index.dropVanishedReferrers( pages );
        index.publish();
    }

    /**
     * Returns whether the ReferenceManager has completed its initialization.
     * During startup, the ReferenceManager may be accessed before initialization
     * completes. Callers can use this method to check if full reference data
     * is available.
     *
     * @return true if initialization has completed, false otherwise
     */
    @Override
    public boolean isInitialized() {
        return initialized.get();
    }

    /**
     * Logs a debug message if the ReferenceManager is accessed before initialization.
     * This is not an error - the manager will return empty/partial results gracefully.
     */
    private void warnIfNotInitialized() {
        if ( !initialized.get() ) {
            LOG.debug( "ReferenceManager accessed before initialization complete - returning partial results" );
        }
    }

    /** Replaces the index with a snapshot read from disk. */
    synchronized void adopt( final ReferenceSnapshotStore.Snapshot snapshot ) {
        index.adopt( snapshot );
        index.publish();
    }

    /** Flushes a pending write of the reference database when the filter chain is torn down (engine shutdown). */
    @Override
    public void destroy( final Engine engine ) {
        snapshots.destroy();
    }

    private String getHashFileName( final String pageName ) {
        return attributeStore.hashFileName( pageName );
    }

    /**
     *  Reads the serialized data from the disk back to memory. Returns the date when the data was last written on disk
     */
    synchronized long unserializeAttrsFromDisk( final Page p ) throws IOException, ClassNotFoundException {
        return attributeStore.read( p );
    }

    /**
     *  Writes the page's attributes to its attribute file.  The format is private, don't touch it.
     */
    synchronized void serializeAttrsToDisk( final Page p ) {
        attributeStore.write( p );
    }

    /**
     *  After the page has been saved, updates the reference lists.
     *
     *  @param context {@inheritDoc}
     *  @param content {@inheritDoc}
     */
    @Override
	public void postSave( final Context context, final String content ) {
        final Page page = context.getPage();
        updateReferences( page.getName(), scanWikiLinks( page, content ) );
        serializeAttrsToDisk( page );
    }

    /**
     * Extracts all internal wiki links from a page's raw text using lightweight regex scanning instead of the full
     * Markdown rendering pipeline; see {@link WikiLinkScanner#scan}.
     *
     * @param page     the WikiPage to scan
     * @param pagedata the raw page contents (may include YAML frontmatter)
     * @return a Collection of local wiki page names referenced in the text
     */
    @Override
    public Collection< String > scanWikiLinks( final Page page, final String pagedata ) {
        return linkScanner.scan( page, pagedata );
    }

    /**
     * Re-scans every page whose text contains a native {@code [[ ]]} link and refreshes its references. Run when the
     * structural title index becomes ready: pages first scanned while it was warming (or before this feature
     * existed) recorded fallback names, so backlinks missed them and renames could not follow them. Deferred to the
     * end of {@link #initialize} when the manager is not yet initialised.
     */
    public void rescanNativeWikiLinks() {
        scan.rescanWhenReady( initialized );
    }

    /** Test seam: replaces the resolver used to canonicalise native link targets. */
    void setWikiLinkResolver( final WikiLinkResolver resolver ) {
        linkScanner.setWikiLinkResolver( resolver );
    }

    /**
     * Updates the refersTo and referredBy hashmaps when a page has been deleted.
     * <P>
     * Within the refersTo map the pagename is a key. The whole key-value-set has to be removed to keep the map clean.
     * Within the referredBy map the name is stored as a value. Since a key can have more than one value we have to
     * delete just the key-value-pair referring page:deleted page.
     *
     *  @param page Name of the page to remove from the maps.
     */
    @Override
    public void pageRemoved( final Page page ) {
        pageRemoved( page.getName() );
    }

    private void pageRemoved( final String pageName ) {
        removeFromIndex( pageName );
        requestSnapshotSave(); // coalesced; see ReferenceSnapshotStore
    }

    /** The index and attribute-cache half of {@link #pageRemoved(String)}. */
    private synchronized void removeFromIndex( final String pageName ) {
        index.remove( pageName );
        index.publish();

        //  Remove any traces from the disk, too
        attributeStore.delete( pageName );
    }

    /**
     *  Updates all references for the given page.
     *
     *  @param page wiki page for which references should be updated
     */
    @Override
    public void updateReferences( final Page page ) {
        final String pageData = pageManager.getPureText( page.getName(), WikiProvider.LATEST_VERSION );
        updateReferences( page.getName(), scanWikiLinks( page, pageData ) );
    }

    /**
     *  Updates the referred pages of a new or edited WikiPage. If a refersTo entry for this page already exists, it is removed
     *  and a new one is built from scratch. Also calls updateReferredBy() for each referenced page.
     *  <P>
     *  This is the method to call when a new page has been created, and we want to a) set up its references and b) notify the
     *  referred pages of the references. Use this method during run-time.
     *
     *  @param page Name of the page to update.
     *  @param references A Collection of Strings, each one pointing to a page this page references.
     */
    @Override
    public void updateReferences( final String page, final Collection< String > references ) {
        internalUpdateReferences( page, references );
        requestSnapshotSave();
    }

    /**
     *  Updates the referred pages of a new or edited WikiPage. If a refersTo entry for this page already exists, it is
     *  removed and a new one is built from scratch. Also calls updateReferredBy() for each referenced page.
     *  <p>
     *  This method does not synchronize the database to disk.
     *
     *  @param page Name of the page to update.
     *  @param references A Collection of Strings, each one pointing to a page this page references.
     */
    synchronized void internalUpdateReferences( final String page, final Collection< String > references) {
        index.update( page, references );
        index.publish();
    }

    /**
     * Returns the refers-to list. For debugging.
     *
     * @return The refers-to list.
     */
    protected Map< String, Collection< String > > getRefersTo() {
        return index.refersToMap();
    }

    /**
     * Returns the referred-by list. For debugging.
     *
     * @return Referred-by lists.
     */
    protected Map< String, Set< String > > getReferredBy() {
        return index.referredByMap();
    }

    /**
     * When initially building a ReferenceManager from scratch, call this method BEFORE calling updateReferences() with
     * a full list of existing page names. It builds the refersTo and referredBy key lists, thus enabling updateReferences()
     * to function correctly.
     * <P>
     * This method should NEVER be called after initialization. It clears all mappings from the reference tables.
     *
     * @param pages a Collection containing WikiPage objects.
     */
    synchronized void buildKeyLists( final Collection< Page > pages ) {
        index.buildKeyLists( pages );
        index.publish();
    }

    /**
     * Clears the references to a certain page, so it's no longer in the map.
     *
     * @param pagename  Name of the page to clear references for.
     */
    @Override
    public synchronized void clearPageEntries( final String pagename ) {
        index.clearPageEntries( pagename );
        index.publish();
    }

    /**
     *  Finds all unreferenced pages. This requires a linear scan through referredBy to locate keys with null or empty values.
     *
     *  @return The Collection of Strings (may be incomplete if called before initialization completes)
     */
    @Override
    public Collection< String > findUnreferenced() {
        warnIfNotInitialized();
        return index.findUnreferenced();
    }

    /**
     * Finds all references to non-existant pages. This requires a linear scan through refersTo values; each value
     * must have a corresponding key entry in the reference Maps, otherwise such a page has never been created.
     * <P>
     * Returns a Collection containing Strings of unreferenced page names. Each non-existant page name is shown only
     * once - we don't return information on who referred to it.
     *
     * @return A Collection of Strings (may be incomplete if called before initialization completes)
     */
    @Override
    public Collection< String > findUncreated() {
        warnIfNotInitialized();
        return index.findUncreated();
    }

    /**
     * Find all pages that refer to this page. Returns an empty set if the page does not exist or is not referenced at all,
     * otherwise returns a collection containing page names (String) that refer to this one.
     * <p>
     * @param pagename The page to find referrers for.
     * @return A Set of Strings.  Returns an empty set if the page does not exist, has no references,
     *         or if the ReferenceManager has not yet been initialized. Never returns null.
     */
    @Override
    public Set< String > findReferrers( final String pagename ) {
        warnIfNotInitialized();
        // Answered from the immutable published view: no monitor, so a save never blocks a reader.
        return index.findReferrers( pagename );
    }

    /**
     *  Returns all pages that refer to this page.  Note that this method returns an unmodifiable Map, which may be abruptly changed.
     *  So any access to any iterator may result in a ConcurrentModificationException.
     *  <p>
     *  The advantages of using this method over findReferrers() is that it is very fast, as it does not create a new object.
     *  The disadvantages are that it does not do any mapping between plural names, and you may end up getting a
     *  ConcurrentModificationException.
     *
     * @param pageName Page name to query.
     * @return A Set of Strings containing the names of all the pages that refer to this page.  May return null, if the page does
     *         not exist, has not been indexed yet, or if the ReferenceManager has not yet been initialized.
     * @since 2.2.33
     */
    @Override
    public Set< String > findReferredBy( final String pageName ) {
        warnIfNotInitialized();
        final String finalName = getFinalPageName( pageName );
        return index.findReferredBy( finalName );
    }

    /**
     *  Returns all pages that this page refers to.  You can use this as a quick way of getting the links from a page, but note
     *  that it does not link any InterWiki, image, or external links.  It does contain attachments, though.
     *  <p>
     *  The returned value is a Collection, because a page may refer to another page multiple times.
     *
     * @param pageName Page name to query
     * @return A Collection of Strings containing the names of the pages that this page refers to. Returns an empty collection
     *         if the page does not exist, has not been indexed yet, or if the ReferenceManager has not yet been initialized.
     *         Never returns null.
     * @since 2.2.33
     */
    @Override
    public Collection< String > findRefersTo( final String pageName ) {
        warnIfNotInitialized();
        final String finalName = getFinalPageName( pageName );
        return index.findRefersTo( finalName );
    }

    /**
     * This 'deepHashCode' can be used to determine if there were any modifications made to the underlying to and by maps of the
     * ReferenceManager. The maps of the ReferenceManager are not synchronized, so someone could add/remove entries in them while the
     * hashCode is being computed. The hash is recomputed on every call and retried if a concurrent modification occurs.
     *
     * @return Sum of the hashCodes for the to and by maps of the ReferenceManager
     * @since 2.3.24
     */
    public int deepHashCode() {
        return index.deepHashCode();
    }

    /**
     *  Returns a list of all pages that the ReferenceManager knows about. This should be roughly equivalent to
     *  PageManager.getAllPages(), but without the potential disk access overhead.  Note that this method is not guaranteed
     *  to return a Set of really all pages (especially during startup), but it is very fast.
     *
     *  @return A Set of all defined page names that ReferenceManager knows about (may be incomplete during initialization).
     *  @since 2.3.24
     */
    @Override
    public Set< String > findCreated() {
        warnIfNotInitialized();
        return index.findCreated();
    }

    private String getFinalPageName( final String orig ) {
        try {
            final String resolvedName = engine.getFinalPageName( orig );
            return resolvedName != null ? resolvedName : orig;
        } catch( final ProviderException e ) {
            LOG.error( "Error while trying to fetch a page name; trying to cope with the situation.", e );
            return orig;
        }
    }

    /**
     *  {@inheritDoc}
     */
    @Override
	public void actionPerformed( final WikiEvent event ) {
        if( event instanceof WikiPageEvent pageEvent && pageEvent.getType() == WikiPageEvent.PAGE_DELETED ) {
            final String pageName = pageEvent.getPageName();
            if( pageName != null ) {
                pageRemoved( pageName );
            }
        }
    }

}
