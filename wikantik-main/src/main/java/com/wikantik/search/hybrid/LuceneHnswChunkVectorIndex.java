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
import org.apache.lucene.codecs.Codec;
import org.apache.lucene.codecs.KnnVectorsFormat;
import org.apache.lucene.codecs.lucene104.Lucene104Codec;
import org.apache.lucene.codecs.lucene104.Lucene104HnswScalarQuantizedVectorsFormat;
import org.apache.lucene.codecs.lucene99.Lucene99HnswVectorsFormat;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.KnnFloatVectorField;
import org.apache.lucene.document.NumericDocValuesField;
import org.apache.lucene.document.SortedDocValuesField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.NumericDocValues;
import org.apache.lucene.index.ReaderUtil;
import org.apache.lucene.index.SortedDocValues;
import org.apache.lucene.index.Term;
import org.apache.lucene.index.VectorSimilarityFunction;
import org.apache.lucene.util.quantization.QuantizedByteVectorValues;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.KnnFloatVectorQuery;
import org.apache.lucene.search.SearcherManager;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.util.BytesRef;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.store.Directory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * In-process Lucene HNSW dense-retrieval backend. Holds a RAM-resident
 * ({@link ByteBuffersDirectory}) Lucene index with one document per chunk
 * carrying a {@link KnnFloatVectorField}. Built at boot from
 * {@code content_chunk_embeddings} (see the DataSource constructor, added in a
 * later task) and kept current via {@code upsertChunks}.
 *
 * <p>Score: Lucene's {@link VectorSimilarityFunction#COSINE} score is
 * {@code (1 + cos) / 2}; we map back to raw cosine ({@code 2*score - 1}) so the
 * "larger is better" scale matches {@link InMemoryChunkVectorIndex}.</p>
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
    private volatile long lastRebuildMillis;
    // Live doc count cached on the writer thread in commitAndRefresh() so the
    // hot read path (isReady(), called by DenseRetriever before every query)
    // is an O(1) volatile read rather than a second SearcherManager acquire.
    private volatile int cachedSize;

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

    /** Test seam: build an empty index of the given dimension, no DB load. */
    static LuceneHnswChunkVectorIndex forTesting( final int dim, final HnswParams params ) {
        return new LuceneHnswChunkVectorIndex( dim, params );
    }

    LuceneHnswChunkVectorIndex( final int dim, final HnswParams params ) {
        this.jdbc = null;
        this.modelCode = null;
        initMachinery( dim, params );
    }

    /**
     * Production constructor: builds the index from {@code content_chunk_embeddings}.
     * Fail-closed — a DB error during the initial load logs {@code WARN} and leaves
     * an empty index so hybrid retrieval degrades to BM25 rather than blocking boot.
     */
    public LuceneHnswChunkVectorIndex( final javax.sql.DataSource dataSource,
                                       final String modelCode,
                                       final int dim,
                                       final HnswParams params ) {
        if ( dataSource == null ) throw new IllegalArgumentException( "dataSource must not be null" );
        if ( modelCode == null || modelCode.isBlank() ) {
            throw new IllegalArgumentException( "modelCode must not be blank" );
        }
        this.jdbc = new Jdbc( dataSource );
        this.modelCode = modelCode;
        initMachinery( dim, params );
        reload();
    }

    /** Public accessor for the configured model code (used by the factory test + metrics). */
    public String modelCode() {
        return modelCode;
    }

    private void initMachinery( final int dim, final HnswParams params ) {
        if ( dim <= 0 ) throw new IllegalArgumentException( "dim must be positive, got " + dim );
        java.util.Objects.requireNonNull( params, "params must not be null" );
        this.dim = dim;
        this.efSearch = params.efSearch();
        try {
            // In-memory (ByteBuffersDirectory), never closed on shutdown — the writer
            // and searcherManager fields hold everything callers need; this local isn't
            // shared (PMD.SingularField).
            final Directory directory = new ByteBuffersDirectory();
            final IndexWriterConfig cfg = new IndexWriterConfig().setCodec( hnswCodec( params ) );
            this.writer = new IndexWriter( directory, cfg );
            this.writer.commit();
            this.searcherManager = new SearcherManager( directory, null );
        } catch ( final java.io.IOException e ) {
            throw new IllegalStateException( "Failed to initialise Lucene HNSW index", e );
        }
    }

    /** Codec that forces our HNSW build params on the vector field. */
    private static Codec hnswCodec( final HnswParams params ) {
        // Resolved once, outside the anonymous subclass: KnnVectorsFormat instances are
        // stateless factories, so building one per field lookup would be pure waste.
        final KnnVectorsFormat format = vectorsFormat( params );
        return new Lucene104Codec() {
            @Override
            public KnnVectorsFormat getKnnVectorsFormatForField( final String field ) {
                return format;
            }
        };
    }

    /**
     * float32 by default; scalar-quantized when {@link HnswParams.Quantization} asks for it.
     *
     * <p>Quantization targets the dominant cost measured in the 2026-09-25 profiling campaign:
     * {@code topKChunks} was 36.77% of all CPU and 58.25% of its leaf samples sat in
     * {@code ByteBuffersDataInput.readFloats} versus 13.70% in the cosine math — the vector
     * READ, not the arithmetic. A 1024-dim float32 vector costs a 4 KB read for every
     * candidate the graph visits; 7-bit encoding makes that ~1 KB.</p>
     *
     * <p>The field stays a {@code KnnFloatVectorField} either way — only the codec changes —
     * and the index is rebuilt from {@code content_chunk_embeddings} on boot, so switching
     * needs no migration.</p>
     */
    private static KnnVectorsFormat vectorsFormat( final HnswParams params ) {
        final QuantizedByteVectorValues.ScalarEncoding encoding = switch ( params.quantization() ) {
            case NONE -> null;
            case SEVEN_BIT -> QuantizedByteVectorValues.ScalarEncoding.SEVEN_BIT;
            case UNSIGNED_BYTE -> QuantizedByteVectorValues.ScalarEncoding.UNSIGNED_BYTE;
            case PACKED_NIBBLE -> QuantizedByteVectorValues.ScalarEncoding.PACKED_NIBBLE;
        };
        return encoding == null
            ? new Lucene99HnswVectorsFormat( params.m(), params.efConstruction() )
            : new Lucene104HnswScalarQuantizedVectorsFormat(
                encoding, params.m(), params.efConstruction() );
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
            searcherManager.maybeRefresh();
            cachedSize = size();
            lastRebuildMillis = System.currentTimeMillis();
            return true;
        } catch ( final IOException e ) {
            LOG.warn( "Lucene HNSW commit/refresh failed: {}", e.getMessage(), e );
            return false;
        }
    }

    /**
     * Resolves one docid-SORTED batch of hits, writing each hit's chunk id and page name into
     * the per-query buffers at its original score-order index, and returns how many it resolved.
     *
     * <p>Because the batch is ordered by docid, a single docvalues iterator per leaf only ever
     * moves forward, which is the whole point of the batching: {@code advanceExact} is
     * forward-only, so the previous per-hit acquisition had to construct a fresh iterator for
     * every hit. Extracted from {@link #topKChunks} to keep that method under the
     * cognitive-complexity ratchet; the logic is unchanged.</p>
     *
     * @return the number of hits in this batch whose docvalues resolved
     */
    private int resolveBatch( final long[] byDocId, final List< LeafReaderContext > leaves,
                              final long[] chunkIdHi, final long[] chunkIdLo,
                              final String[] pageNames, final boolean[] resolved ) throws IOException {
        int leafIndex = -1;
        LeafReaderContext ctx = null;
        NumericDocValues hiDv = null;
        NumericDocValues loDv = null;
        SortedDocValues pgDv = null;
        int count = 0;
        for ( final long packed : byDocId ) {
            final int doc = ( int ) ( packed >>> 32 );
            final int hitIndex = ( int ) ( packed & 0xffffffffL );
            final int li = ReaderUtil.subIndex( doc, leaves );
            if ( li != leafIndex ) {
                leafIndex = li;
                ctx = leaves.get( li );
                hiDv = ctx.reader().getNumericDocValues( FIELD_CHUNK_ID_HI );
                loDv = ctx.reader().getNumericDocValues( FIELD_CHUNK_ID_LO );
                pgDv = ctx.reader().getSortedDocValues( FIELD_PAGE );
            }
            final int localDoc = doc - ctx.docBase;
            if ( hiDv == null || loDv == null
                    || !hiDv.advanceExact( localDoc ) || !loDv.advanceExact( localDoc ) ) {
                LOG.warn( "Lucene HNSW: no chunk_id docvalue for doc {}, skipping", doc );
                continue;
            }
            chunkIdHi[ hitIndex ] = hiDv.longValue();
            chunkIdLo[ hitIndex ] = loDv.longValue();
            pageNames[ hitIndex ] = ( pgDv != null && pgDv.advanceExact( localDoc ) )
                ? pgDv.lookupOrd( pgDv.ordValue() ).utf8ToString()
                : "";
            resolved[ hitIndex ] = true;
            count++;
        }
        return count;
    }

    @Override
    public List< ScoredChunk > topKChunks( final float[] queryVec, final int k ) {
        if ( queryVec == null ) throw new IllegalArgumentException( "queryVec must not be null" );
        if ( k <= 0 ) throw new IllegalArgumentException( "k must be positive, got " + k );
        if ( queryVec.length != dim ) {
            throw new IllegalStateException( "queryVec length " + queryVec.length
                + " does not match index dimension " + dim );
        }
        IndexSearcher searcher = null;
        try {
            searcher = searcherManager.acquire();
            if ( searcher.getIndexReader().numDocs() == 0 ) return List.of();
            return searchAndResolve( searcher, queryVec, k );
        } catch ( final IOException e ) {
            LOG.warn( "Lucene HNSW topKChunks failed (k={}): {}", k, e.getMessage(), e );
            return List.of();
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

    /**
     * Runs the KNN query and turns its hits into at most {@code k} scored chunks in score order.
     *
     * <p>Resolves the docvalues in DOCID order, acquiring SortedDocValues once per
     * (leaf, field) instead of once per hit.
     * {@code getSortedDocValues()} is not a cheap accessor: it constructs a fresh TermsDict with its own
     * block buffers. Called twice per hit at the shipped k=300 that is up to 600 constructions per query,
     * and it measured as the single largest allocator in the process (TermsDict.&lt;init&gt; = 11% of ALL
     * allocation samples; topKChunks = 41% overall).</p>
     *
     * <p>The previous per-hit acquisition existed because {@code advanceExact} is forward-only while KNN
     * hits arrive in SCORE order, so one shared iterator would seek backwards. Walking a docid-SORTED
     * batch fixes that properly: a single iterator per leaf only ever moves forward. Results are then
     * emitted in the original score order, so the returned list is byte-identical to what the per-hit
     * version produced; this is purely an allocation fix and cannot move the nDCG parity gate.</p>
     *
     * <p>Batching by remaining-needed keeps the work O(k), not O(fetch): normally one batch of k resolves
     * cleanly and the loop exits. Extra batches only happen in the should-never-happen case of a hit with
     * a missing docvalue.</p>
     */
    private List< ScoredChunk > searchAndResolve( final IndexSearcher searcher, final float[] queryVec,
                                                  final int k ) throws IOException {
        final int fetch = Math.max( k, efSearch );
        final KnnFloatVectorQuery query = new KnnFloatVectorQuery( FIELD_VEC, queryVec, fetch );
        final TopDocs hits = searcher.search( query, fetch );
        final List< LeafReaderContext > leaves = searcher.getIndexReader().leaves();
        final int hitCount = hits.scoreDocs.length;
        final long[] chunkIdHi = new long[ hitCount ];
        final long[] chunkIdLo = new long[ hitCount ];
        final String[] pageNames = new String[ hitCount ];
        final boolean[] resolved = new boolean[ hitCount ];

        int cursor = 0;
        int resolvedCount = 0;
        while ( resolvedCount < k && cursor < hitCount ) {
            final int end = Math.min( hitCount, cursor + ( k - resolvedCount ) );
            // Pack (docid, scoreDocs index) so one primitive sort orders the batch by docid while
            // remembering each hit's score-order position. docids are non-negative, so the packed
            // high bits sort correctly.
            final long[] byDocId = new long[ end - cursor ];
            for ( int i = cursor; i < end; i++ ) {
                byDocId[ i - cursor ] = ( ( long ) hits.scoreDocs[ i ].doc << 32 ) | ( i & 0xffffffffL );
            }
            Arrays.sort( byDocId );
            resolvedCount += resolveBatch( byDocId, leaves, chunkIdHi, chunkIdLo, pageNames, resolved );
            cursor = end;
        }

        // Emit in the original SCORE order, taking the first k that resolved -
        // exactly the selection the per-hit loop made.
        final List< ScoredChunk > out = new ArrayList<>( Math.min( k, hitCount ) );
        for ( int i = 0; i < hitCount && out.size() < k; i++ ) {
            if ( !resolved[ i ] ) continue;
            final double cosine = 2.0 * hits.scoreDocs[ i ].score - 1.0;
            out.add( new ScoredChunk( new UUID( chunkIdHi[ i ], chunkIdLo[ i ] ), pageNames[ i ], cosine ) );
        }
        return out;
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
        IndexSearcher searcher = null;
        try {
            searcher = searcherManager.acquire();
            return searcher.getIndexReader().numDocs();
        } catch ( final IOException e ) {
            LOG.warn( "Lucene HNSW size() failed: {}", e.getMessage(), e );
            return 0;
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
            commitAndRefresh();
            LOG.info( "Lucene HNSW index loaded: model={} rows={} dim={}", modelCode, loadedHolder[ 0 ], dim );
            return true;
        } catch ( final java.sql.SQLException | java.io.IOException e ) {
            LOG.warn( "Lucene HNSW reload failed (model={}); prior index contents preserved: {}",
                modelCode, e.getMessage(), e );
            return false;
        }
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
