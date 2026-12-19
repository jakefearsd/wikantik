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

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.custom.CustomAnalyzer;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.NumericDocValuesField;
import org.apache.lucene.document.SortedDocValuesField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.NumericDocValues;
import org.apache.lucene.index.ReaderUtil;
import org.apache.lucene.index.SortedDocValues;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.util.BytesRef;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.search.SearcherFactory;
import org.apache.lucene.search.SearcherManager;
import org.apache.lucene.search.similarities.BM25Similarity;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.store.Directory;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * In-RAM Lucene BM25 index over content chunks — the lexical half of chunk-level
 * hybrid retrieval. The shipped context bundle ranks chunks by dense vector
 * similarity only ({@link DenseChunkSectionSource}); this supplies a true BM25
 * lexical ranking so {@code HybridChunkSectionSource} can RRF-fuse the two
 * (exact terms, rare tokens, acronyms, identifiers — dense retrieval's blind spots).
 *
 * <p>One {@link ByteBuffersDirectory} doc per chunk: analysed {@code text}, the
 * {@code chunk_id} and {@code page_name} as indexed (not stored) terms, and docvalues
 * for reading a hit back: the id as two numeric halves, the page as a sorted value. Queries are built from analysed tokens
 * (OR of {@link TermQuery}s) so no queryparser dependency is needed. Enabled by
 * {@code wikantik.bundle.bm25.enabled} — see the bundle wiring.
 *
 * <h2>Staying current</h2>
 *
 * <p>The index is maintained in place, not snapshotted. {@link #upsertChunks} is
 * driven from the chunk-projection seam on every save, so a page becomes lexically
 * retrievable as soon as it has been chunked. That deliberately does <em>not</em>
 * depend on the embedding backend: BM25 needs only chunk text, and it is precisely
 * the half that has to keep working when embeddings are unavailable.</p>
 *
 * <p>Reconciliation is <em>page-scoped</em> rather than id-scoped. The save-time
 * notification carries only the ids a page still has, so a page re-chunked from three
 * chunks down to one would otherwise leave the two dropped chunks searchable forever.
 * Rewriting every affected page wholesale is self-healing and bounded by page size.</p>
 *
 * <p>Reads go through a {@link SearcherManager}, so queries in flight during a refresh
 * finish against a consistent point-in-time view.</p>
 */
public final class LuceneBm25ChunkIndex {

    private static final Logger LOG = LogManager.getLogger( LuceneBm25ChunkIndex.class );
    static final String F_ID = "chunk_id";
    static final String F_PAGE = "page_name";
    static final String F_TEXT = "text";
    // The chunk id is a unique UUID per document, so it is written as two plain numeric docvalues (as the
    // HNSW index does) rather than a stored field: topKChunks reads up to k=300 ids per query and a stored
    // document costs an LZ4 block decompression per hit (23% of all CPU at the load-test knee).
    static final String F_ID_HI = "chunk_id_hi";
    static final String F_ID_LO = "chunk_id_lo";
    private static final int MAX_QUERY_TERMS = 1024;

    /** Minimal chunk projection the index needs (id, owning page, body). */
    public record IndexedChunk( UUID id, String pageName, String text ) {}

    private final Analyzer analyzer;
    private final Bm25ChunkStore store;   // null for the in-list (test) constructors
    private final Directory directory;
    private final IndexWriter writer;
    private final SearcherManager searcherManager;
    /**
     * Live doc count, refreshed on the writer thread. Cached rather than read through
     * the {@link SearcherManager} because {@link #topKChunks} consults it before every
     * query and an acquire/release pair per query is pure overhead.
     */
    private volatile int cachedSize;

    public LuceneBm25ChunkIndex( final List< IndexedChunk > chunks ) {
        this( chunks, new StandardAnalyzer() );
    }

    public LuceneBm25ChunkIndex( final List< IndexedChunk > chunks, final Analyzer analyzer ) {
        this( analyzer, null );
        replaceAll( chunks );
    }

    private LuceneBm25ChunkIndex( final Analyzer analyzer, final DataSource dataSource ) {
        this.analyzer = analyzer;
        this.store = dataSource == null ? null : new Bm25ChunkStore( dataSource );
        this.directory = new ByteBuffersDirectory();
        try {
            final IndexWriterConfig cfg = new IndexWriterConfig( analyzer ).setSimilarity( new BM25Similarity() );
            this.writer = new IndexWriter( directory, cfg );
            this.writer.commit();
            // BM25 similarity is applied by the SearcherFactory, once per searcher at
            // creation. It must NOT be set on the acquired searcher inside topKChunks:
            // SearcherManager hands the same IndexSearcher to every concurrent request
            // thread, so mutating it per query is a data race on shared state.
            this.searcherManager = new SearcherManager( directory, new SearcherFactory() {
                @Override
                public IndexSearcher newSearcher( final IndexReader reader, final IndexReader previous ) {
                    final IndexSearcher s = new IndexSearcher( reader );
                    s.setSimilarity( new BM25Similarity() );
                    return s;
                }
            } );
        } catch ( final IOException e ) {
            throw new IllegalStateException( "Failed to build BM25 chunk index", e );
        }
    }

    /**
     * Loads every chunk's text from {@code kg_content_chunks} and builds the index with the
     * given analyzer. The returned index keeps the {@link DataSource} so it can be refreshed
     * incrementally afterwards — see {@link #upsertChunks}.
     */
    public static LuceneBm25ChunkIndex fromDataSource( final DataSource ds, final Analyzer analyzer ) {
        final LuceneBm25ChunkIndex index = new LuceneBm25ChunkIndex( analyzer, ds );
        index.replaceAll( index.store.loadAll() );
        return index;
    }

    /**
     * Re-indexes every page touched by {@code chunkIds}, so content saved after the index
     * was built becomes lexically retrievable without a restart.
     *
     * <p>Called on the embedding executor's thread (never the save thread) for every batch
     * of changed chunks, whether or not the embedding attempt for that batch succeeded.</p>
     *
     * <p>Fail-closed: any SQL or IO failure logs at {@code WARN} and leaves the previous
     * contents in place, so a transient database blip degrades to staleness rather than
     * emptying the lexical half of the fusion mid-flight.</p>
     */
    public void upsertChunks( final Collection< UUID > chunkIds ) {
        if ( store == null || chunkIds == null || chunkIds.isEmpty() ) return;
        upsert( new LinkedHashSet<>( chunkIds ) );
    }

    /** {@link #upsertChunks}' work; false (WARN logged, prior contents kept) when it failed. */
    private boolean upsert( final Set< UUID > targets ) {
        try {
            final Set< String > pages = store.pagesFor( targets );
            final List< IndexedChunk > current = pages.isEmpty() ? List.of() : store.loadByPages( pages );

            // Rewrite each affected page wholesale: delete every doc carrying its
            // page_name, then re-add the chunks the page currently has.
            for ( final String page : pages ) {
                writer.deleteDocuments( new Term( F_PAGE, page ) );
            }
            // Ids we were notified about that no longer exist anywhere — their page could
            // not be resolved above, so drop them by id or they would linger indefinitely.
            final Set< UUID > alive = new HashSet<>();
            for ( final IndexedChunk c : current ) alive.add( c.id() );
            for ( final UUID id : targets ) {
                if ( !alive.contains( id ) ) writer.deleteDocuments( new Term( F_ID, id.toString() ) );
            }
            for ( final IndexedChunk c : current ) addDocument( c );
            commitAndRefresh();
            return true;
        } catch ( final SQLException | IOException e ) {
            LOG.warn( "BM25 chunk upsert failed ({} ids); prior index contents preserved: {}",
                targets.size(), e.getMessage(), e );
            return false;
        }
    }

    /**
     * Brings the index current for {@code changedChunkIds} and drops every indexed chunk the database no longer holds,
     * without rewriting the rest: for an index that was complete at some moment and has missed only the changes to
     * those chunks since, this leaves it as a {@link #reload()} would.
     *
     * @param changedChunkIds the chunks added, removed or rewritten since the index was last complete
     * @return true when the index is now current; false when it could not be brought current (the caller reloads)
     */
    public boolean applyDelta( final Collection< UUID > changedChunkIds ) {
        if ( store == null ) return true;   // in-list (test) instance: nothing to catch up from
        return LuceneChunkIds.deltaTargets( "BM25", changedChunkIds, searcherManager, F_ID_HI, F_ID_LO,
                store::allIds ).map( targets -> targets.isEmpty() || upsert( targets ) ).orElse( false );
    }

    /**
     * Full rebuild from the database. Fail-closed in the same way as {@link #upsertChunks}:
     * a load failure leaves the existing index untouched rather than blanking it.
     *
     * @return true when the index was rebuilt; false when the load failed
     */
    public boolean reload() {
        if ( store == null ) return true;   // in-list (test) instance: nothing to reload from
        final List< IndexedChunk > chunks;
        try {
            chunks = store.loadAll();
        } catch ( final IllegalStateException e ) {
            LOG.warn( "BM25 chunk reload failed; prior index contents preserved: {}", e.getMessage(), e );
            return false;
        }
        replaceAll( chunks );
        LOG.info( "BM25 chunk index reloaded: chunks={}", cachedSize );
        return true;
    }

    /** Wipes the index and rebuilds it from {@code chunks}. Used by construction and {@link #reload}. */
    private void replaceAll( final List< IndexedChunk > chunks ) {
        try {
            writer.deleteAll();
            for ( final IndexedChunk c : chunks ) {
                addDocument( c );
            }
            commitAndRefresh();
        } catch ( final IOException e ) {
            throw new IllegalStateException( "Failed to build BM25 chunk index", e );
        }
    }

    /** Stages one chunk, replacing any existing doc with the same id. */
    private void addDocument( final IndexedChunk c ) throws IOException {
        if ( c == null || c.text() == null || c.text().isBlank() ) return;
        final Document doc = new Document();
        final String page = c.pageName() == null ? "" : c.pageName();
        // Indexed (not stored) for the delete-by-term paths; read back from the docvalues below.
        doc.add( new StringField( F_ID, c.id().toString(), Field.Store.NO ) );
        doc.add( new StringField( F_PAGE, page, Field.Store.NO ) );
        doc.add( new NumericDocValuesField( F_ID_HI, c.id().getMostSignificantBits() ) );
        doc.add( new NumericDocValuesField( F_ID_LO, c.id().getLeastSignificantBits() ) );
        doc.add( new SortedDocValuesField( F_PAGE, new BytesRef( page ) ) );
        doc.add( new TextField( F_TEXT, c.text(), Field.Store.NO ) );
        writer.updateDocument( new Term( F_ID, c.id().toString() ), doc );
    }

    /** Publishes staged writes to readers and refreshes the cached doc count. */
    private void commitAndRefresh() throws IOException {
        writer.commit();
        searcherManager.maybeRefreshBlocking();
        final IndexSearcher searcher = searcherManager.acquire();
        try {
            cachedSize = searcher.getIndexReader().numDocs();
        } finally {
            searcherManager.release( searcher );
        }
    }

    /**
     * Analyzer selector. {@code "code"} → a code-aware analyzer that splits camelCase and
     * snake_case so natural-language queries ("actor system", "add conditional edges") match
     * identifier tokens ({@code ActorSystem}, {@code add_conditional_edges}); {@code preserveOriginal}
     * keeps the whole token too, so exact-symbol queries still match. Anything else → StandardAnalyzer.
     */
    public static Analyzer analyzerFor( final String name ) {
        if ( !"code".equalsIgnoreCase( name ) ) return new StandardAnalyzer();
        try {
            return CustomAnalyzer.builder()
                .withTokenizer( "whitespace" )
                .addTokenFilter( "worddelimitergraph",
                    "generateWordParts", "1", "generateNumberParts", "1",
                    "splitOnCaseChange", "1", "splitOnNumerics", "1",
                    "catenateWords", "0", "catenateNumbers", "0", "catenateAll", "0",
                    "preserveOriginal", "1" )
                .addTokenFilter( "lowercase" )
                .addTokenFilter( "flattengraph" )
                .build();
        } catch ( final IOException e ) {
            LOG.warn( "Failed to build code analyzer; falling back to StandardAnalyzer: {}", e.getMessage() );
            return new StandardAnalyzer();
        }
    }

    /** Top-{@code k} chunks by BM25 score, highest first. Never throws → empty on any failure. */
    public List< ScoredChunk > topKChunks( final String queryText, final int k ) {
        if ( queryText == null || queryText.isBlank() || cachedSize == 0 || k <= 0 ) return List.of();
        IndexSearcher searcher = null;
        try {
            searcher = searcherManager.acquire();   // already BM25-configured by the SearcherFactory
            final Query query = buildQuery( queryText );
            final TopDocs hits = searcher.search( query, k );
            return resolveHits( searcher, hits );
        } catch ( final IOException | RuntimeException e ) {
            LOG.warn( "BM25 chunk query failed for '{}': {}", queryText, e.getMessage() );
            return List.of();
        } finally {
            if ( searcher != null ) {
                try {
                    searcherManager.release( searcher );
                } catch ( final IOException e ) {
                    LOG.warn( "BM25 searcher release failed: {}", e.getMessage(), e );
                }
            }
        }
    }

    /**
     * Reads each hit's id and page from docvalues. Hits arrive in score order but docvalues iterators only
     * move forward, so the doc ids are walked in ascending order (one iterator set per leaf) and the
     * result is emitted in the original score order.
     */
    private static List< ScoredChunk > resolveHits( final IndexSearcher searcher, final TopDocs hits ) throws IOException {
        final ScoreDoc[] sds = hits.scoreDocs;
        final long[] hi = new long[ sds.length ];
        final long[] lo = new long[ sds.length ];
        final String[] pages = new String[ sds.length ];
        final boolean[] ok = new boolean[ sds.length ];
        final long[] byDoc = new long[ sds.length ];
        for ( int i = 0; i < sds.length; i++ ) {
            byDoc[ i ] = ( ( long ) sds[ i ].doc << 32 ) | i;
        }
        java.util.Arrays.sort( byDoc );
        final List< LeafReaderContext > leaves = searcher.getIndexReader().leaves();
        int leafIdx = -1;
        LeafReaderContext ctx = null;
        NumericDocValues hiDv = null;
        NumericDocValues loDv = null;
        SortedDocValues pgDv = null;
        for ( final long packed : byDoc ) {
            final int doc = ( int ) ( packed >>> 32 );
            final int idx = ( int ) ( packed & 0xffffffffL );
            final int li = ReaderUtil.subIndex( doc, leaves );
            if ( li != leafIdx ) {
                leafIdx = li;
                ctx = leaves.get( li );
                hiDv = ctx.reader().getNumericDocValues( F_ID_HI );
                loDv = ctx.reader().getNumericDocValues( F_ID_LO );
                pgDv = ctx.reader().getSortedDocValues( F_PAGE );
            }
            final int local = doc - ctx.docBase;
            if ( hiDv == null || loDv == null || !hiDv.advanceExact( local ) || !loDv.advanceExact( local ) ) {
                LOG.warn( "BM25 chunk index: no chunk_id docvalue for doc {}, skipping", doc );
                continue;
            }
            hi[ idx ] = hiDv.longValue();
            lo[ idx ] = loDv.longValue();
            pages[ idx ] = pgDv != null && pgDv.advanceExact( local ) ? pgDv.lookupOrd( pgDv.ordValue() ).utf8ToString() : "";
            ok[ idx ] = true;
        }
        final List< ScoredChunk > out = new ArrayList<>( sds.length );
        for ( int i = 0; i < sds.length; i++ ) {
            if ( ok[ i ] ) out.add( new ScoredChunk( new UUID( hi[ i ], lo[ i ] ), pages[ i ], sds[ i ].score ) );
        }
        return out;
    }

    /** Live document count. */
    public int size() {
        return cachedSize;
    }

    /** OR of the analysed query terms — pure-core Lucene, no queryparser dependency. */
    private Query buildQuery( final String queryText ) throws IOException {
        final BooleanQuery.Builder b = new BooleanQuery.Builder();
        int n = 0;
        try ( TokenStream ts = analyzer.tokenStream( F_TEXT, queryText ) ) {
            final CharTermAttribute term = ts.addAttribute( CharTermAttribute.class );
            ts.reset();
            while ( ts.incrementToken() && n < MAX_QUERY_TERMS ) {
                b.add( new TermQuery( new Term( F_TEXT, term.toString() ) ), BooleanClause.Occur.SHOULD );
                n++;
            }
            ts.end();
        }
        return b.build();
    }
}
