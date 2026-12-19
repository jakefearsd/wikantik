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
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.index.VectorSimilarityFunction;
import org.apache.lucene.search.IndexSearcher;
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
 * {@code content_chunk_embeddings} (see the DataSource constructor, added in a
 * later task) and kept current via {@code upsertChunks}.
 *
 * <p>Score: Lucene's {@link VectorSimilarityFunction#COSINE} score is
 * {@code (1 + cos) / 2}; we map back to raw cosine ({@code 2*score - 1}) so the
 * "larger is better" scale matches {@link InMemoryChunkVectorIndex}.</p>
 *
 * <p>One segment: every segment is a separate HNSW graph and a query walks all of them, so the index is kept
 * merged to a single segment. A reload builds into a large RAM buffer and merges before publishing; saves land
 * in small segments that a debounced background merge folds back in. The merge never blocks a save
 * ({@link IndexWriter} accepts writes while it runs) and the save path's own commit-and-refresh makes a save
 * visible immediately, merged or not.</p>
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
    private volatile long lastRebuildMillis;
    // Live doc count cached on the writer thread in commitAndRefresh() so the
    // hot read path (isReady(), called by DenseRetriever before every query)
    // is an O(1) volatile read rather than a second SearcherManager acquire.
    private volatile int cachedSize;

    /** Debounce before folding the small segments a save leaves behind back into the main graph. */
    static final long DEFAULT_MERGE_DELAY_MILLIS = 30_000L;
    /** Bulk-load RAM buffer: above the production index size so a reload flushes one segment, still bounded. */
    private static final double BULK_LOAD_RAM_BUFFER_MB = 256.0;

    private static final String LOAD_SQL =
        "SELECT e.chunk_id, c.page_name, e.dim, e.vec "
      + "FROM content_chunk_embeddings e "
      + "JOIN kg_content_chunks c ON c.id = e.chunk_id "
      + "WHERE e.model_code = ?";

    private static final String LOAD_BY_IDS_SQL =
        "SELECT e.chunk_id, c.page_name, e.dim, e.vec "
      + "FROM content_chunk_embeddings e "
      + "JOIN kg_content_chunks c ON c.id = e.chunk_id "
      + "WHERE e.model_code = ? AND e.chunk_id = ANY (?)";

    /** A read against an acquired searcher. */
    @FunctionalInterface
    private interface SearcherCall< T > {
        T apply( IndexSearcher searcher ) throws IOException;
    }

    /**
     * Runs {@code call} on an acquired searcher and always releases it. Fail-closed: an I/O failure or a use
     * after {@link #close()} logs {@code WARN} and yields {@code fallback}.
     */
    private < T > T withSearcher( final String what, final T fallback, final SearcherCall< T > call ) {
        IndexSearcher searcher = null;
        try {
            searcher = searcherManager.acquire();
            return call.apply( searcher );
        } catch ( final AlreadyClosedException | IOException e ) {
            LOG.warn( "Lucene HNSW {} failed: {}", what, e.getMessage(), e );
            return fallback;
        } finally {
            if ( searcher != null ) {
                try {
                    searcherManager.release( searcher );
                } catch ( final IOException e ) {
                    LOG.warn( "Lucene HNSW searcher release failed: {}", e.getMessage(), e );
                }
            }
        }
    }

    /** Number of Lucene segments in the currently published searcher (one graph per segment). */
    int segmentCount() {
        return withSearcher( "segmentCount()", -1, sr -> sr.getIndexReader().leaves().size() );
    }

    /** Test seam: as {@link #forTesting(int, HnswParams)} with an explicit merge debounce. */
    static LuceneHnswChunkVectorIndex forTesting( final int dim, final HnswParams params, final long mergeDelayMillis ) {
        final LuceneHnswChunkVectorIndex idx = new LuceneHnswChunkVectorIndex( dim, params );
        idx.merger.setDelayMillis( mergeDelayMillis );
        return idx;
    }

    /** Test seam: as {@link #forTesting(int, HnswParams, long)} with a memory-mapped directory under {@code workDir}. */
    static LuceneHnswChunkVectorIndex forTesting( final int dim, final HnswParams params, final long mergeDelayMillis,
                                                  final Path workDir ) {
        final LuceneHnswChunkVectorIndex idx = new LuceneHnswChunkVectorIndex( dim, params, workDir );
        idx.merger.setDelayMillis( mergeDelayMillis );
        return idx;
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
            final IndexWriterConfig cfg = new IndexWriterConfig().setCodec( HnswCodecs.hnswCodec( params ) )
                .setRAMBufferSizeMB( BULK_LOAD_RAM_BUFFER_MB );
            this.writer = new IndexWriter( directory, cfg );
            this.writer.commit();
            this.searcherManager = new SearcherManager( directory, null );
        } catch ( final java.io.IOException e ) {
            throw new IllegalStateException( "Failed to initialise Lucene HNSW index", e );
        }
    }

    /**
     * Opens the index directory: memory-mapped under {@code workDir} when given, else (or when it cannot be
     * created) the heap. Sets {@link #indexDir} only for the mapped case.
     */
    private Directory openDirectory( final Path workDir ) {
        if ( workDir == null ) {
            return new ByteBuffersDirectory();
        }
        try {
            final HnswIndexDirectory.Mapped mapped = HnswIndexDirectory.open( workDir );
            this.indexDir = mapped.path();
            return mapped.directory();
        } catch ( final IOException | RuntimeException e ) {
            LOG.warn( "Lucene HNSW: cannot create a memory-mapped index under {} ({}); falling back to the heap",
                workDir, e.getMessage(), e );
            return new ByteBuffersDirectory();
        }
    }

    /**
     * Stops the background merge and releases the index: the mapped files are unmapped once the last
     * in-flight search has released its searcher, and the on-disk directory is removed. Idempotent.
     */
    public void close() {
        if ( closed ) return;
        closed = true;
        merger.close();
        try {
            searcherManager.close();
            writer.close();
            directory.close();
        } catch ( final IOException | RuntimeException e ) {
            LOG.warn( "Lucene HNSW close failed: {}", e.getMessage(), e );
        }
        if ( indexDir != null ) {
            HnswIndexDirectory.release( indexDir );
        }
    }

    /** Add or replace the vector for a chunk. Caller must {@link #commitAndRefresh()} to publish. */
    public void addOrReplace( final UUID chunkId, final String pageName, final float[] vec ) {
        if ( chunkId == null || vec == null ) {
            throw new IllegalArgumentException( "chunkId and vec must not be null" );
        }
        if ( vec.length != dim ) {
            LOG.warn( "Lucene HNSW: chunk {} dim={} differs from index dim={}, skipping",
                chunkId, vec.length, dim );
            return;
        }
        try {
            final String safePage = pageName == null ? "" : pageName;
            final Document doc = new Document();
            doc.add( new KnnFloatVectorField( FIELD_VEC, vec, VectorSimilarityFunction.COSINE ) );
            // Indexed (NOT stored) so updateDocument/deleteDocuments by the chunk_id
            // term still works for upsert/delete.
            doc.add( new StringField( FIELD_CHUNK_ID, chunkId.toString(), Field.Store.NO ) );
            // DocValues for cheap per-hit retrieval — columnar, no stored-field LZ4
            // block decompression on the query path. The id goes in as two longs (see
            // FIELD_CHUNK_ID_HI); page_name stays sorted, where the low cardinality makes
            // a shared term dictionary the right structure.
            doc.add( new NumericDocValuesField( FIELD_CHUNK_ID_HI, chunkId.getMostSignificantBits() ) );
            doc.add( new NumericDocValuesField( FIELD_CHUNK_ID_LO, chunkId.getLeastSignificantBits() ) );
            doc.add( new SortedDocValuesField( FIELD_PAGE, new BytesRef( safePage ) ) );
            writer.updateDocument( new Term( FIELD_CHUNK_ID, chunkId.toString() ), doc );
        } catch ( final IOException e ) {
            LOG.warn( "Lucene HNSW addOrReplace failed for chunk {}: {}", chunkId, e.getMessage(), e );
        }
    }

    /** Remove a chunk. Caller must {@link #commitAndRefresh()} to publish. */
    public void delete( final UUID chunkId ) {
        if ( chunkId == null ) return;
        try {
            writer.deleteDocuments( new Term( FIELD_CHUNK_ID, chunkId.toString() ) );
        } catch ( final IOException e ) {
            LOG.warn( "Lucene HNSW delete failed for chunk {}: {}", chunkId, e.getMessage(), e );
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
        try {
            writer.commit();
            // Blocking: the background merge refreshes too, and a non-blocking maybeRefresh() that loses
            // that race returns without refreshing, leaving this save invisible until the next refresh.
            searcherManager.maybeRefreshBlocking();
            cachedSize = size();
            lastRebuildMillis = System.currentTimeMillis();
            if ( segmentCount() > 1 ) merger.schedule();
            return true;
        } catch ( final IOException e ) {
            LOG.warn( "Lucene HNSW commit/refresh failed: {}", e.getMessage(), e );
            return false;
        }
    }

    /**
     * Merges every segment into one and publishes it. Runs on the merge thread only. Saves keep flowing through
     * the same {@link IndexWriter} while this runs, so nothing is blocked or lost; anything that lands during the
     * merge is a new small segment and reschedules another round.
     */
    private void backgroundMerge() {
        if ( closed ) return;
        try {
            writer.forceMerge( 1 );
            writer.commit();
            searcherManager.maybeRefreshBlocking();
            cachedSize = size();
        } catch ( final org.apache.lucene.index.MergePolicy.MergeAbortedException e ) {
            LOG.info( "Lucene HNSW background merge aborted (index reset underneath it): {}", e.getMessage() );
        } catch ( final AlreadyClosedException e ) {
            LOG.info( "Lucene HNSW background merge stopped: index closed" );
            return;
        } catch ( final IOException | RuntimeException e ) {
            LOG.warn( "Lucene HNSW background merge failed: {}", e.getMessage(), e );
        }
        if ( !closed && segmentCount() > 1 ) merger.schedule();
    }

    @Override
    public List< ScoredChunk > topKChunks( final float[] queryVec, final int k ) {
        if ( queryVec == null ) throw new IllegalArgumentException( "queryVec must not be null" );
        if ( k <= 0 ) throw new IllegalArgumentException( "k must be positive, got " + k );
        if ( queryVec.length != dim ) {
            throw new IllegalStateException( "queryVec length " + queryVec.length
                + " does not match index dimension " + dim );
        }
        if ( closed ) return List.of();
        return withSearcher( "topKChunks (k=" + k + ")", List.<ScoredChunk>of(), sr ->
            sr.getIndexReader().numDocs() == 0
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
        return withSearcher( "size()", 0, sr -> sr.getIndexReader().numDocs() );
    }

    /** Wall-clock millis of the most recent successful {@link #commitAndRefresh()}. */
    public long lastRebuildMillis() {
        return lastRebuildMillis;
    }

    /** Full rebuild from the database. Fail-closed: SQL errors log WARN and leave the prior contents. */
    @Override
    public boolean reload() {
        if ( jdbc == null ) return true; // test-only instance
        try {
            final int[] loadedHolder = { 0 };
            writer.deleteAll();
            jdbc.forEachRow( LOAD_SQL, ps -> ps.setString( 1, modelCode ), 500, rs -> {
                if ( addRow( rs ) ) loadedHolder[ 0 ]++;
            } );
            mergeToOneSegment();
            commitAndRefresh();
            LOG.info( "Lucene HNSW index loaded: model={} rows={} dim={}", modelCode, loadedHolder[ 0 ], dim );
            return true;
        } catch ( final java.sql.SQLException | java.io.IOException e ) {
            LOG.warn( "Lucene HNSW reload failed (model={}); prior index contents preserved: {}",
                modelCode, e.getMessage(), e );
            return false;
        }
    }

    /**
     * Folds a bulk load that overflowed the RAM buffer into one segment before it is published, so the first
     * searcher after a (re)load walks a single graph. Blocks only the reloading thread; concurrent saves proceed.
     */
    private void mergeToOneSegment() throws IOException {
        writer.commit();
        writer.forceMerge( 1 );   // a no-op when the load already flushed a single segment
    }

    /** Incremental update for a handful of changed chunks (called from the async index listener). */
    @Override
    public void upsertChunks( final java.util.Collection< java.util.UUID > chunkIds ) {
        if ( jdbc == null || chunkIds == null || chunkIds.isEmpty() ) return;
        final java.util.Set< java.util.UUID > targets = new java.util.HashSet<>( chunkIds );
        final java.util.UUID[] targetArr = targets.toArray( new java.util.UUID[ 0 ] );
        try {
            final java.util.Set< java.util.UUID > seen = new java.util.HashSet<>();
            jdbc.withConnection( conn -> {
                jdbc.forEachRow( conn, LOAD_BY_IDS_SQL,
                    ps -> {
                        ps.setString( 1, modelCode );
                        ps.setArray( 2, conn.createArrayOf( "uuid", targetArr ) );
                    },
                    0,
                    rs -> {
                        final java.util.UUID id = rs.getObject( 1, java.util.UUID.class );
                        if ( addRow( rs ) ) seen.add( id );
                    } );
                return null;
            } );
            for ( final java.util.UUID id : targets ) {
                if ( !seen.contains( id ) ) delete( id );
            }
            if ( !commitAndRefresh() ) {
                // Commit/refresh failed: the staged adds/deletes are not visible.
                // Recover with a full reload so the index doesn't silently serve a
                // stale view until the next successful write.
                LOG.warn( "Lucene HNSW upsert commit failed (model={}, ids={}); rebuilding via reload",
                    modelCode, targets.size() );
                reload();
            }
        } catch ( final java.sql.SQLException e ) {
            LOG.warn( "Lucene HNSW upsert failed (model={}, ids={}); falling back to reload: {}",
                modelCode, targets.size(), e.getMessage(), e );
            reload();
        }
    }

    /** Decode one result-set row and stage an addOrReplace. Returns false if the row was skipped. */
    private boolean addRow( final java.sql.ResultSet rs ) throws java.sql.SQLException {
        final java.util.UUID id = rs.getObject( 1, java.util.UUID.class );
        final String page = rs.getString( 2 );
        final int rowDim = rs.getInt( 3 );
        final byte[] raw = rs.getBytes( 4 );
        if ( rowDim != dim ) {
            LOG.warn( "Lucene HNSW: chunk {} dim={} differs from index dim={}, skipping", id, rowDim, dim );
            return false;
        }
        try {
            final float[] v = ChunkVectorBytes.decode( id, raw, rowDim );
            if ( v == null ) return false;
            addOrReplace( id, page, v );
            return true;
        } catch ( final IllegalStateException e ) {
            // Corrupt vector bytes (length mismatch) — skip the row rather than let
            // the unchecked exception escape reload()/the constructor and disable the
            // whole backend. Fail-closed: one bad row must not block boot.
            LOG.warn( "Lucene HNSW: skipping chunk {} with corrupt vector bytes: {}", id, e.getMessage() );
            return false;
        }
    }
}
