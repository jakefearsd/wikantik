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
package com.wikantik.search.hybrid;

import com.wikantik.jdbc.Jdbc;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.KnnFloatVectorField;
import org.apache.lucene.document.NumericDocValuesField;
import org.apache.lucene.document.SortedDocValuesField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.Term;
import org.apache.lucene.index.VectorSimilarityFunction;
import org.apache.lucene.search.SearcherManager;
import org.apache.lucene.util.BytesRef;
import org.apache.lucene.store.AlreadyClosedException;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.store.Directory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/**
 * In-process Lucene HNSW dense-retrieval backend. Holds a Lucene index (memory-mapped under the instance's
 * work directory when one is supplied, off the Java heap; otherwise a heap {@link ByteBuffersDirectory})
 * with one document per chunk carrying a {@link KnnFloatVectorField}. Built at boot from
 * {@code content_chunk_embeddings} (the DataSource constructors) and kept current via {@code upsertChunks}.
 *
 * <p>Score: Lucene's {@link VectorSimilarityFunction#COSINE} score is
 * {@code (1 + cos) / 2}; we map back to raw cosine ({@code 2*score - 1}) so the
 * "larger is better" scale matches {@link InMemoryChunkVectorIndex}.</p>
 *
 * <p>One segment: every segment is a separate HNSW graph and a query walks all of them, so the index is kept
 * merged to a single segment. A reload builds into a large RAM buffer and merges before publishing; saves land
 * in small segments that a debounced background merge folds back in. The merge never blocks a save
 * ({@link IndexWriter} accepts writes while it runs) and the save path's own commit-and-refresh makes a save
 * visible immediately, merged or not. The exception is a save that lands during a reload: it is parked and becomes
 * visible when the reload ends.</p>
 *
 * <p>Thread safety: queries ({@link #topKChunks}, {@link #isReady}) take no lock; they read the published
 * searcher and a volatile size. Writes and the merge go through the one {@link IndexWriter}; the {@link ReloadGate}
 * decides who may publish, and {@code writer} is only replaced while a reload holds the exclusive side.</p>
 *
 * <p>Fail-closed: query/refresh failures log {@code WARN} and yield an empty
 * result or {@code isReady()==false} so hybrid retrieval degrades to BM25.</p>
 *
 * <p>See {@code docs/superpowers/specs/2026-05-22-lucene-hnsw-dense-retrieval-design.md}.</p>
 */
public final class LuceneHnswChunkVectorIndex implements RefreshableChunkVectorIndex {

    private static final Logger LOG = LogManager.getLogger( LuceneHnswChunkVectorIndex.class );

    static final String FIELD_VEC      = "vec";
    static final String FIELD_CHUNK_ID = "chunk_id";
    static final String FIELD_PAGE     = "page_name";
    // The chunk id is a UUID: unique per document, so a SortedDocValues term dictionary
    // would have cardinality equal to the doc count and every lookupOrd would binary-search
    // and LZ4-decompress a dictionary block to rebuild a 36-char string we then parse back
    // into the same 128 bits. Storing the two halves as plain numeric docvalues makes the
    // per-hit read a packed-long access instead. Profiling attributed 56% of topKChunks
    // (about 11% of all application CPU under load) to this docvalue resolution.
    static final String FIELD_CHUNK_ID_HI = "chunk_id_hi";
    static final String FIELD_CHUNK_ID_LO = "chunk_id_lo";

    private final Jdbc jdbc;         // null in the test-only constructor
    private final String modelCode;  // null in the test-only constructor
    private int dim;
    private int efSearch;
    private IndexWriter writer;
    private SearcherManager searcherManager;
    private Directory directory;
    private Path indexDir;            // null for the heap directory
    private final DebouncedTask merger =
        new DebouncedTask( "wikantik-hnsw-merge", DEFAULT_MERGE_DELAY_MILLIS, this::backgroundMerge );
    private volatile boolean closed;
    /** Write lock: a reload. Read lock: a save's commit, a background merge. */
    private final ReloadGate gate = new ReloadGate();
    private HnswDbSync sync;
    private HnswParams params;
    /** Epoch milliseconds of the last successful publish; 0 until one happens. */
    private volatile long lastRebuildMillis;
    // Live doc count cached on the writer thread in commitAndRefresh() so the
    // hot read path (isReady(), called by DenseRetriever before every query)
    // is an O(1) volatile read rather than a second SearcherManager acquire.
    private volatile int cachedSize;

    /** Debounce before folding the small segments a save leaves behind back into the main graph. */
    static final long DEFAULT_MERGE_DELAY_MILLIS = 30_000L;
    /** How long {@link #close()} waits for a running reload, delta or merge to let go of the index. */
    static final long CLOSE_WAIT_SECONDS = 10L;
    /** Bulk-load RAM buffer: above the production index size so a reload flushes one segment, still bounded. */
    private static final double BULK_LOAD_RAM_BUFFER_MB = 256.0;

    /** As {@link HnswSearchers#withSearcher} on this index's searcher manager. */
    private < T > T withSearcher( final String what, final T fallback, final HnswSearchers.SearcherCall< T > call ) {
        return HnswSearchers.withSearcher( searcherManager, what, fallback, call );
    }

    /** Number of Lucene segments in the currently published searcher (one graph per segment). */
    int segmentCount() {
        return withSearcher( "segmentCount()", -1, sr -> HnswHitResolver.leafCount( sr ) );
    }

    /** Test seam: as {@link #forTesting(int, HnswParams)} with an explicit merge debounce. */
    static LuceneHnswChunkVectorIndex forTesting( final int dim, final HnswParams params, final long mergeDelayMillis ) {
        final LuceneHnswChunkVectorIndex idx = new LuceneHnswChunkVectorIndex( dim, params );
        idx.merger.delayTo( mergeDelayMillis );
        return idx;
    }

    /** Test seam: as {@link #forTesting(int, HnswParams, long)} with a memory-mapped directory under {@code workDir}. */
    static LuceneHnswChunkVectorIndex forTesting( final int dim, final HnswParams params, final long mergeDelayMillis,
                                                  final Path workDir ) {
        final LuceneHnswChunkVectorIndex idx = new LuceneHnswChunkVectorIndex( dim, params, workDir );
        idx.merger.delayTo( mergeDelayMillis );
        return idx;
    }

    /** Test seam: changes the background-merge debounce. */
    void mergeDelayForTesting( final long millis ) {
        merger.delayTo( millis );
    }

    /** Directory the index is memory-mapped from, or {@code null} when it is on the heap. */
    Path indexDirectory() {
        return indexDir;
    }

    /** Test seam: build an empty index of the given dimension, no DB load. */
    static LuceneHnswChunkVectorIndex forTesting( final int dim, final HnswParams params ) {
        return new LuceneHnswChunkVectorIndex( dim, params );
    }

    LuceneHnswChunkVectorIndex( final int dim, final HnswParams params ) {
        this( dim, params, null );
    }

    private LuceneHnswChunkVectorIndex( final int dim, final HnswParams params, final Path workDir ) {
        this.jdbc = null;
        this.modelCode = null;
        initMachinery( dim, params, workDir );
    }

    /**
     * Production constructor with a heap index: builds the index from {@code content_chunk_embeddings}.
     * Fail-closed — a DB error during the initial load logs {@code WARN} and leaves
     * an empty index so hybrid retrieval degrades to BM25 rather than blocking boot.
     */
    public LuceneHnswChunkVectorIndex( final javax.sql.DataSource dataSource,
                                       final String modelCode,
                                       final int dim,
                                       final HnswParams params ) {
        this( dataSource, modelCode, dim, params, null );
    }

    /**
     * As the four-argument constructor, but memory-maps the index from a fresh directory under
     * {@code workDir} (the instance's {@code wikantik.workDir}), keeping it off the Java heap. Stale index
     * directories from a previous run are removed first. If the directory cannot be created the index falls
     * back to the heap with a {@code WARN}. A {@code null} {@code workDir} means heap.
     */
    public LuceneHnswChunkVectorIndex( final javax.sql.DataSource dataSource,
                                       final String modelCode,
                                       final int dim,
                                       final HnswParams params,
                                       final Path workDir ) {
        if ( dataSource == null ) throw new IllegalArgumentException( "dataSource must not be null" );
        if ( modelCode == null || modelCode.isBlank() ) {
            throw new IllegalArgumentException( "modelCode must not be blank" );
        }
        this.jdbc = new Jdbc( dataSource );
        this.modelCode = modelCode;
        this.sync = new HnswDbSync( jdbc, modelCode, dim );
        initMachinery( dim, params, workDir );
        reload();
    }

    /** Public accessor for the configured model code (used by the factory test + metrics). */
    public String modelCode() {
        return modelCode;
    }

    private void initMachinery( final int dim, final HnswParams params, final Path workDir ) {
        if ( dim <= 0 ) throw new IllegalArgumentException( "dim must be positive, got " + dim );
        java.util.Objects.requireNonNull( params, "params must not be null" );
        this.dim = dim;
        this.efSearch = params.efSearch();
        try {
            this.directory = openDirectory( workDir );
            this.params = params;
            this.writer = newWriter();
            this.writer.commit();
            this.searcherManager = new SearcherManager( directory, null );
        } catch ( final java.io.IOException e ) {
            throw new IllegalStateException( "Failed to initialise Lucene HNSW index", e );
        }
    }

    /** Disposable index: no commit on close (it would wait for merges and write a file nobody reads). */
    private IndexWriter newWriter() throws IOException {
        return new IndexWriter( directory, HnswCodecs.writerConfig( params, BULK_LOAD_RAM_BUFFER_MB ) );
    }

    private Directory openDirectory( final Path workDir ) {
        final HnswIndexDirectory.Mapped opened = HnswIndexDirectory.openOrHeap( workDir );
        this.indexDir = opened.path();
        return opened.directory();
    }

    /**
     * Stops the background merge and releases the index: the mapped files are unmapped once the last
     * in-flight search has released its searcher, and the on-disk directory is removed. Idempotent.
     *
     * <p>A reload, delta or merge still running sees the index closed and stops; this waits for it (the exclusive
     * side of the gate) for at most {@link #CLOSE_WAIT_SECONDS}, so the index is not torn down underneath it. Past
     * that it logs a WARN and releases the index anyway: shutdown must finish.</p>
     */
    public void close() {
        if ( closed ) return;
        closed = true;
        merger.close();
        cachedSize = 0;
        gate.runExclusiveWithin( CLOSE_WAIT_SECONDS, "Lucene HNSW close (model=" + modelCode + ")",
            () -> HnswIndexDirectory.closeAndRelease( indexDir, searcherManager, writer, directory ) );
    }

    /** Add or replace the vector for a chunk. Caller must {@link #commitAndRefresh()} to publish. */
    public void addOrReplace( final UUID chunkId, final String pageName, final float[] vec ) {
        if ( chunkId == null || vec == null ) {
            throw new IllegalArgumentException( "chunkId and vec must not be null" );
        }
        if ( closed ) return;
        if ( vec.length != dim ) {
            LOG.warn( "Lucene HNSW: chunk {} dim={} differs from index dim={}, skipping",
                chunkId, vec.length, dim );
            return;
        }
        try {
            final Document doc = HnswDocs.newDocument( chunkId, pageName, vec );
            writer.updateDocument( new Term( FIELD_CHUNK_ID, chunkId.toString() ), doc );
        } catch ( final IOException e ) {
            LOG.warn( "Lucene HNSW addOrReplace failed for chunk {}", chunkId, e );
        }
    }

    /** Remove a chunk. Caller must {@link #commitAndRefresh()} to publish. */
    public void delete( final UUID chunkId ) {
        if ( chunkId == null ) return;
        try {
            writer.deleteDocuments( new Term( FIELD_CHUNK_ID, chunkId.toString() ) );
        } catch ( final IOException e ) {
            LOG.warn( "Lucene HNSW delete failed for chunk {}", chunkId, e );
        }
    }

    /**
     * Commit pending writes and refresh the searcher so queries see them.
     *
     * @return {@code true} if the commit + refresh succeeded; {@code false} if it
     *         failed (logged WARN). A {@code false} return means staged writes are
     *         not yet visible — callers that need durability should recover (e.g.
     *         {@code upsertChunks} falls back to a full {@link #reload()}).
     */
    public boolean commitAndRefresh() {
        if ( !gate.tryEnterShared() ) {
            return true;   // a reload is running; its final publish includes everything staged
        }
        try {
            return publish();
        } finally {
            gate.exitShared();
        }
    }

    /**
     * Commit + refresh with no lock of its own: callers hold the read lock, or the write lock (reload). The
     * commit is only a point for readers and for {@link #restorePriorIndex()}; the directory never fsyncs it.
     */
    private boolean publish() {
        try {
            writer.commit();
            // Blocking: the background merge refreshes too, and a non-blocking maybeRefresh() that loses
            // that race returns without refreshing, leaving this save invisible until the next refresh.
            searcherManager.maybeRefreshBlocking();
            cachedSize = size();
            lastRebuildMillis = System.currentTimeMillis();
            if ( segmentCount() > 1 ) merger.schedule();
            return true;
        } catch ( final IOException | AlreadyClosedException e ) {
            // A closed writer (one that failed to reopen) answers false like any failed commit, so a save takes the
            // reload fallback instead of throwing.
            LOG.warn( "Lucene HNSW commit/refresh failed", e );
            return false;
        }
    }

    /**
     * Merges every segment into one and publishes it. Runs on the merge thread only, under the read lock so a
     * reload (write lock) can never be published half-built; when a reload is running it tries again later.
     * Saves keep flowing through the same {@link IndexWriter} while this runs, so nothing is blocked or lost;
     * anything that lands during the merge is a new small segment and reschedules another round.
     */
    private void backgroundMerge() {
        if ( closed ) return;
        if ( !gate.tryEnterShared() ) {
            merger.schedule();
            return;
        }
        try {
            writer.forceMerge( 1 );
            publish();
        } catch ( final org.apache.lucene.index.MergePolicy.MergeAbortedException e ) {
            LOG.info( "Lucene HNSW background merge aborted", e );
        } catch ( final AlreadyClosedException e ) {
            LOG.info( "Lucene HNSW background merge stopped: index closed" );
        } catch ( final IOException | RuntimeException e ) {
            LOG.warn( "Lucene HNSW background merge failed", e );
        } finally {
            gate.exitShared();
        }
    }

    @Override
    public List< ScoredChunk > topKChunks( final float[] queryVec, final int k ) {
        HnswHitResolver.requireValidQuery( queryVec, k, dim );
        if ( closed ) return List.of();
        return withSearcher( "topKChunks (k=" + k + ")", List.<ScoredChunk>of(), sr ->
            HnswHitResolver.numDocs( sr ) == 0
                ? List.<ScoredChunk>of()
                : HnswHitResolver.searchAndResolve( sr, queryVec, k, efSearch ) );
    }

    @Override
    public boolean isReady() {
        // O(1) volatile read — refreshed by commitAndRefresh(). Avoids a second
        // SearcherManager acquire on the per-query hot path.
        return cachedSize > 0;
    }

    @Override
    public int dimension() {
        return dim;
    }

    /** Live document count. Intended for metrics/admin. */
    @Override
    public int size() {
        return withSearcher( "size()", 0, HnswHitResolver::numDocs );
    }

    /** Wall-clock millis of the most recent successful {@link #commitAndRefresh()}. */
    public long lastRebuildMillis() {
        return lastRebuildMillis;
    }

    /**
     * Full rebuild from the database. Fail-closed: a failure logs WARN and leaves the prior complete index
     * serving.
     *
     * <p>Exclusive: holds the write lock, so no save commit and no background merge can publish the wiped or
     * half-loaded state. A save that arrives meanwhile is parked in {@link ReloadGate} and replayed from the
     * database afterwards, which also repairs a row the reload streamed from a snapshot older than that save.</p>
     */
    @Override
    public boolean reload() {
        if ( jdbc == null ) return true; // test-only instance
        final boolean ok;
        gate.enterExclusive();
        try {
            ok = reloadExclusive();
        } finally {
            gate.exitExclusive();
        }
        replayDeferred();
        return ok;
    }

    private boolean reloadExclusive() {
        try {
            writer.deleteAll();
            final int loaded = sync.loadAll( this::addOrReplace, () -> closed );   // stops once the index is closed
            writer.forceMerge( 1 );   // a no-op when the load already flushed a single segment
            if ( !publish() ) throw new IOException( "commit/refresh failed" );
            LOG.info( "Lucene HNSW index loaded: model={} rows={} dim={}", modelCode, loaded, dim );
            return true;
        } catch ( final java.sql.SQLException | IOException | RuntimeException e ) {
            if ( closed ) {
                LOG.info( "Lucene HNSW reload abandoned: index closed (model={})", modelCode );
                return false;
            }
            LOG.warn( "Lucene HNSW reload failed (model={}); prior index contents preserved",
                modelCode, e );
            restorePriorIndex();
            return false;
        }
    }

    /**
     * Discards everything staged since the last commit (the reload's wipe and partial load) and reopens the
     * writer on the last commit, which is the prior complete index: nothing commits while a reload holds the
     * write lock.
     */
    private void restorePriorIndex() {
        // Never reached once the index is closed: reloadExclusive() returns first, and close() waits for the reload.
        try {
            writer.rollback();
            writer = newWriter();
        } catch ( final IOException | RuntimeException e ) {
            LOG.warn( "Lucene HNSW: could not restore the prior index after a failed reload", e );
        }
    }

    private void replayDeferred() {
        if ( gate.hasDeferred() ) upsertChunks( gate.drain() );
    }

    /** Incremental update for a handful of changed chunks (called from the async index listener). */
    @Override
    public void upsertChunks( final java.util.Collection< java.util.UUID > chunkIds ) {
        if ( jdbc == null || closed || chunkIds == null || chunkIds.isEmpty() ) return;
        final java.util.Set< java.util.UUID > targets = new java.util.HashSet<>( chunkIds );
        if ( !gate.tryEnterShared() ) {
            gate.defer( targets );               // a reload is running: it replays these when it ends
            if ( gate.hasOrphans() ) replayDeferred();   // ...unless it ended just now
            return;
        }
        final boolean needReload;
        try {
            needReload = !upsertShared( targets );
        } finally {
            gate.exitShared();
        }
        if ( needReload ) reload();   // outside the read lock: a read lock cannot be upgraded
    }

    /**
     * Promotion's catch-up: applies {@code changedChunkIds} and drops every vector whose chunk no longer has an
     * embedding of this model, under the shared lock like any save. False, with the index as it was or with only
     * staged changes nobody published, when it could not: the caller reloads in full. A reload running meanwhile
     * (none should: the standby's own catch-up holds no reload at promotion) also answers false.
     */
    @Override
    public boolean applyDelta( final java.util.Collection< java.util.UUID > changedChunkIds ) {
        if ( jdbc == null ) return true; // test-only instance
        if ( closed || !gate.tryEnterShared() ) return false;
        try {
            // Nothing to do is an empty load and a no-op commit.
            return LuceneChunkIds.deltaTargets( "Lucene HNSW (" + modelCode + ")", changedChunkIds, searcherManager,
                FIELD_CHUNK_ID_HI, FIELD_CHUNK_ID_LO, sync::ids ).map( this::upsertShared ).orElse( false );
        } finally {
            gate.exitShared();
        }
    }

    /** @return false when the index could not be brought current and a full reload is needed */
    private boolean upsertShared( final java.util.Set< java.util.UUID > targets ) {
        try {
            final java.util.Set< java.util.UUID > seen = sync.loadByIds( targets, this::addOrReplace );
            final java.util.Set< java.util.UUID > gone = new java.util.HashSet<>( targets );
            gone.removeAll( seen );
            gone.forEach( this::delete );
            if ( publish() ) return true;
            // Commit/refresh failed: the staged adds/deletes are not visible.
            // Recover with a full reload so the index doesn't silently serve a
            // stale view until the next successful write.
            LOG.warn( "Lucene HNSW upsert commit failed (model={}, ids={}); rebuilding via reload",
                modelCode, targets.size() );
        } catch ( final java.sql.SQLException e ) {
            LOG.warn( "Lucene HNSW upsert failed (model={}, ids={}); falling back to reload",
                modelCode, targets.size(), e );
        }
        return false;
    }
}
