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
package com.wikantik.search.subsystem;

import com.wikantik.WikiEngine;
import com.wikantik.api.eval.RetrievalQualityRunner;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.wikantik.search.SearchManager;
import com.wikantik.search.embedding.AsyncEmbeddingIndexListener;
import com.wikantik.search.embedding.BootstrapEmbeddingIndexer;
import com.wikantik.search.embedding.EmbeddingClientFactory;
import com.wikantik.search.embedding.EmbeddingConfig;
import com.wikantik.search.embedding.EmbeddingIndexService;
import com.wikantik.search.embedding.TextEmbeddingClient;
import com.wikantik.search.hybrid.DenseRetriever;
import com.wikantik.search.hybrid.HybridConfig;
import com.wikantik.search.hybrid.HybridFuser;
import com.wikantik.search.hybrid.HybridMetricsBridge;
import com.wikantik.search.hybrid.HybridSearchService;
import com.wikantik.search.hybrid.InMemoryChunkVectorIndex;
import com.wikantik.search.hybrid.QueryEmbedder;
import com.wikantik.search.hybrid.QueryEmbedderConfig;
import com.wikantik.admin.ContentIndexRebuildService;
import com.wikantik.knowledge.eval.DefaultRetrievalQualityRunner;
import com.wikantik.knowledge.eval.RetrievalQualityDao;
import com.wikantik.knowledge.eval.RetrievalQualityMetrics;
import com.wikantik.util.TextUtil;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Optional;
import java.util.Properties;

/**
 * Wiring helpers for the Search subsystem's optional services: hybrid retrieval
 * and the retrieval-quality runner.
 *
 * <p>Phase 9 Ckpt 4c of the wikantik-main decomposition. These methods were
 * previously private helpers on {@link WikiEngine}. Moving them here reduces
 * {@code WikiEngine.java} toward the <1500 LOC target and collocates the
 * construction logic with the subsystem that owns it.</p>
 *
 * <p>Each method takes a {@link WikiEngine} reference and calls
 * {@code engine.setManager(X.class, foo)} to register services in the legacy
 * registry. The registry is not deleted in this checkpoint (that is Ckpt 4d).</p>
 */
public final class SearchWiringHelper {

    private static final Logger LOG = LogManager.getLogger( SearchWiringHelper.class );

    /**
     * Off-thread applier for BM25 refreshes on the no-embedding-client path, where there is
     * no {@code AsyncEmbeddingIndexListener} executor to borrow. Single-threaded so refreshes
     * serialise, and daemon so it can never hold the JVM open.
     *
     * <p>Static, shared by every engine in the JVM, rather than one per wiring call: the
     * branch that uses it is the ordinary configuration for unit tests (no embedding client),
     * which build engines repeatedly, and a per-engine executor would leak a thread apiece.</p>
     */
    private static final java.util.concurrent.Executor BM25_REFRESH =
        java.util.concurrent.Executors.newSingleThreadExecutor( r -> {
            final Thread t = new Thread( r, "wikantik-bm25-refresh" );
            t.setDaemon( true );
            return t;
        } );

    private SearchWiringHelper() {}

    // -----------------------------------------------------------------------
    // Hybrid retrieval
    // -----------------------------------------------------------------------

    /**
     * Resolves the configured dense retrieval backend, defaulting to
     * {@code lucene-hnsw} (true ANN, RAM-backed, incremental upserts — matches
     * prod) when the property is absent. Package-private static so the default
     * is independently testable without standing up the rest of the wiring.
     */
    static String resolveDenseBackend( final Properties props ) {
        return props.getProperty( "wikantik.search.dense.backend", DenseBackend.LUCENE_HNSW.wire() )
            .toLowerCase( java.util.Locale.ROOT );
    }

    /**
     * Wires the hybrid-retrieval infrastructure: embedding client, batch indexer,
     * async listener on {@code ChunkProjector}, in-memory vector index, and the
     * query-side {@link QueryEmbedder}.
     *
     * <p>Every wiring step is flag-gated — when
     * {@link EmbeddingConfig#PROP_ENABLED} is {@code false} the factory returns
     * {@link Optional#empty()} and this method is a no-op.</p>
     *
     * <p>Writes the lifecycle handles back into the engine fields via the package-
     * accessible {@link WikiEngine#setHybridLifecycleHandles} shim.</p>
     */
    @SuppressWarnings( "PMD.CloseResource" ) // Lifecycle handles stored on engine; closed in shutdown().
    public static void wireHybridRetrieval( final Properties props,
                                            final javax.sql.DataSource ds,
                                            final com.wikantik.knowledge.chunking.ChunkProjector chunkProjector,
                                            final com.wikantik.knowledge.chunking.ContentChunkRepository chunkRepo,
                                            final com.wikantik.search.FrontmatterMetadataCache fmCache,
                                            final ContentIndexRebuildService rebuildService,
                                            final WikiEngine engine ) {
        final EmbeddingConfig cfg;
        try {
            cfg = EmbeddingConfig.fromProperties( props );
        } catch ( final IllegalArgumentException e ) {
            LOG.warn( "Invalid embedding configuration; hybrid retrieval disabled: {}", e.getMessage() );
            return;
        }
        final Optional< TextEmbeddingClient > clientOpt = EmbeddingClientFactory.create( cfg );
        if ( clientOpt.isEmpty() ) {
            wireLexicalOnly( props, ds, chunkProjector, chunkRepo, engine );
            return;
        }
        final String modelCode = cfg.model().code();
        final com.wikantik.search.embedding.activity.EmbeddingActivityLog embedActivityLog =
            com.wikantik.search.embedding.activity.EmbeddingActivityLogHolder.getOrCreate( props );
        final TextEmbeddingClient client = embedActivityLog.enabled()
            ? new com.wikantik.search.embedding.activity.RecordingEmbeddingClient(
                  clientOpt.get(), embedActivityLog, cfg.backend(), modelCode )
            : clientOpt.get();

        // Contextual document embeddings (2026-06-14 win, section recall@12 ~0.60 → ~0.74):
        // prepend each chunk's frontmatter context (title | cluster | section | summary) before
        // embedding. Resolved per page from the frontmatter cache; the indexer memoises per run.
        final java.util.function.Function< String, com.wikantik.search.embedding.EmbeddingTextBuilder.PageContext >
            ctxResolver = pageContextResolver( fmCache );
        final EmbeddingIndexService indexService =
            new EmbeddingIndexService( ds, client, cfg.batchSize(), ctxResolver, cfg.commitBatchSize() );
        indexService.setLiveValuesSource( () -> com.wikantik.livevalues.LiveValuesLookup.of( engine ) );
        engine.setManager( EmbeddingIndexService.class, indexService );

        // Pick the dense retrieval backend up front so DenseRetriever (constructed
        // below) actually holds the configured impl. The index built here is the
        // single canonical instance: it is set via engine.setChunkVectorIndex(...)
        // below, and SearchSubsystemFactory.Services.chunkVectorIndex() (read by
        // DefaultContextRetrievalService) reuses it rather than building its own.
        // Default lucene-hnsw: true ANN (sub-linear queries), RAM-backed,
        // incremental upserts — matches prod. 'inmemory' remains for dev corpora.
        final String denseBackend = resolveDenseBackend( props );

        final DenseWiring dense = buildDenseWiring( denseBackend, ds, modelCode, props, engine );
        if ( dense == null ) {
            return;
        }
        final com.wikantik.search.hybrid.ChunkVectorIndex vectorIndex = dense.vectorIndex();

        // Register the single canonical ChunkVectorIndex instance for EVERY backend
        // (not just inmemory, as before this fix) so SearchSubsystemFactory — which
        // runs later in WikiEngine.initialize() (buildSearchSubsystem(), after
        // wireHybridRetrieval inside initDataSourceSubsystems()) — can resolve and reuse
        // *this* instance via engine.getChunkVectorIndex() instead of constructing
        // an orphaned second instance from the same wikantik.search.dense.backend
        // property. That second instance never received the
        // AsyncEmbeddingIndexListener upserts wired below, so it would silently go
        // stale until restart — the sharing fix keeps both consumers (this method's
        // HybridSearchService/bundle sources, and DefaultContextRetrievalService's
        // ContributingChunkAssembler downstream of
        // SearchSubsystem.Services.chunkVectorIndex()) reading the same object.
        // A typed field rather than the manager registry (getChunkVectorIndex/
        // setChunkVectorIndex on WikiEngine) so SearchSubsystemFactory's read of it
        // doesn't add a new engine.getManager() call site (see DecompositionArchTest).
        engine.setChunkVectorIndex( vectorIndex );

        // Built before the listener below so the same object can be both kept current on
        // every save AND handed to the bundle sources further down. null when BM25 is
        // disabled or its build failed — every use site is null-guarded.
        final com.wikantik.search.hybrid.LuceneBm25ChunkIndex bm25Index = buildBm25Index( props, ds );
        registerBm25Index( engine, bm25Index );

        wireEmbeddingListener( indexService, modelCode, dense, bm25Index, chunkProjector, engine );

        if ( rebuildService != null ) {
            rebuildService.setEmbeddingHook( indexService, modelCode );
        }

        final QueryEmbedderConfig qeCfg = QueryEmbedderConfig.fromProperties( props );
        final QueryEmbedder embedder =
            new QueryEmbedder( client, qeCfg, java.time.Clock.systemUTC() );
        engine.setManager( QueryEmbedder.class, embedder );

        final HybridConfig hybridCfg;
        try {
            hybridCfg = HybridConfig.fromProperties( props );
        } catch ( final IllegalArgumentException e ) {
            LOG.warn( "Invalid hybrid retrieval configuration; hybrid search disabled: {}", e.getMessage() );
            LOG.info( "Hybrid retrieval wired (embedding-only; search path NOT enabled)" );
            return;
        }
        final DenseRetriever denseRetriever =
            new DenseRetriever( vectorIndex,
                hybridCfg.pageAggregation(), hybridCfg.denseChunkTop(), hybridCfg.densePageTop() );
        final HybridFuser fuser =
            new HybridFuser( hybridCfg.rrfK(),
                hybridCfg.bm25Weight(), hybridCfg.denseWeight(), hybridCfg.rrfTruncate() );
        final HybridSearchService hybridSearch =
            new HybridSearchService( embedder, denseRetriever, fuser, hybridCfg.enabled() );
        engine.setManager( HybridSearchService.class, hybridSearch );

        // Global dense-chunk candidate source for the context bundle (optionally BM25-hybrid).
        // Built here where the embedder + vector index are in scope; read at
        // the retrieval-patch seam. The 2026-06-14 measurement showed retrieving the top-K chunks
        // directly (no page pre-select) realises the section-recall ceiling (recall@12 0.735) where
        // the page-gated path only reaches ~0.685.
        engine.setBundleSectionSources( buildBundleSourceMap( props, embedder, vectorIndex, chunkRepo, bm25Index ) );

        final BootstrapEmbeddingIndexer bootstrap =
            startBootstrap( ds, indexService, modelCode, dense, engine );

        final io.micrometer.core.instrument.MeterRegistry meterRegistry =
            com.wikantik.api.observability.MeterRegistryHolder.get();
        HybridMetricsBridge.register( meterRegistry, embedder, bootstrap, vectorIndex );

        registerCaffeineMetrics( meterRegistry, chunkRepo, fmCache );

        // Lucene HNSW size + last-rebuild gauges are published by HybridMetricsBridge
        // (above) under the standard wikantik.search.hybrid.vector_index.* names, so
        // dashboards watching the inmemory/pgvector backends cover lucene-hnsw too.

        LOG.info( "Hybrid retrieval wired (model={}, embed_backend={}, dense_backend={})",
            modelCode, cfg.backend(), denseBackend );
    }

    /**
     * The no-embedding-client path (master flag off, or the {@code wikantik.genai.mode} ceiling).
     *
     * <p>The BM25 chunk index needs no LLM, so the bundle's HYBRID/LEXICAL sources are wired with a
     * disabled embedder and {@code /api/bundle} keeps serving (BM25-only ranking) with the inference host
     * gone. DENSE remains present but returns empty candidates (logged per query), an honest answer to an
     * explicitly-dense request.</p>
     */
    private static void wireLexicalOnly( final Properties props, final javax.sql.DataSource ds,
                                         final com.wikantik.knowledge.chunking.ChunkProjector chunkProjector,
                                         final com.wikantik.knowledge.chunking.ContentChunkRepository chunkRepo,
                                         final WikiEngine engine ) {
        final com.wikantik.search.hybrid.LuceneBm25ChunkIndex lexicalOnlyIndex =
            buildBm25Index( props, ds );
        registerBm25Index( engine, lexicalOnlyIndex );
        engine.setBundleSectionSources( buildBundleSourceMap(
            props, QueryEmbedder.disabled(), null, chunkRepo, lexicalOnlyIndex ) );
        // Keep it current directly off the projector: this branch never builds an
        // AsyncEmbeddingIndexListener, so without this the one ranker still standing
        // would freeze at its startup snapshot — worst of all in exactly the
        // degraded mode where it is the ONLY ranker.
        if ( lexicalOnlyIndex != null && chunkProjector != null ) {
            chunkProjector.addPostChunkSink(
                ids -> BM25_REFRESH.execute( () -> lexicalOnlyIndex.upsertChunks( ids ) ) );
            // Removed / re-keyed chunk ids (page delete, rename, a save that drops chunks):
            // the upsert re-reads them, evicting a missing row and re-keying a moved one.
            chunkProjector.addIndexRefreshSink(
                ids -> BM25_REFRESH.execute( () -> lexicalOnlyIndex.upsertChunks( ids ) ) );
        }
        LOG.info( "Embedding client absent — bundle sources wired BM25-only (LEXICAL/HYBRID)" );
    }

    /**
     * Resolves a page's frontmatter into the {@code PageContext} that is prepended to its chunks before
     * embedding. A missing cache yields {@code EMPTY}; a blank title falls back to the page slug (as the
     * 2026-06-14 spike did), cluster and summary pass through as their string form or null.
     */
    private static java.util.function.Function< String, com.wikantik.search.embedding.EmbeddingTextBuilder.PageContext >
            pageContextResolver( final com.wikantik.search.FrontmatterMetadataCache fmCache ) {
        return pageName -> {
            if ( fmCache == null ) {
                return com.wikantik.search.embedding.EmbeddingTextBuilder.PageContext.EMPTY;
            }
            final java.util.Map< String, Object > meta = fmCache.get( pageName, null );
            final Object title   = meta.get( "title" );
            final Object cluster = meta.get( "cluster" );
            final Object summary = meta.get( "summary" );
            String t = title == null ? null : title.toString();
            if ( t == null || t.isBlank() ) t = pageName;   // fall back to slug, like the spike
            return new com.wikantik.search.embedding.EmbeddingTextBuilder.PageContext(
                t,
                cluster == null ? null : cluster.toString(),
                summary == null ? null : summary.toString() );
        };
    }

    /**
     * What the configured dense backend contributes to the wiring.
     *
     * @param vectorIndex      the single canonical index instance
     * @param indexReloadHook  bootstrap reload after a bulk re-embed (a no-op for pgvector)
     * @param denseIndexEmpty  true when the in-memory dense index holds nothing (e.g. its boot-time load
     *                         failed), so the bootstrap's stale pass reloads it even when it upserted nothing
     * @param upsertCallback   incremental refresh for {@code AsyncEmbeddingIndexListener.setPostIndexCallback}
     *                         (a {@code Consumer<List<UUID>>}); null for pgvector, which needs none
     */
    private record DenseWiring( com.wikantik.search.hybrid.ChunkVectorIndex vectorIndex,
                                Runnable indexReloadHook,
                                java.util.function.BooleanSupplier denseIndexEmpty,
                                java.util.function.Consumer< java.util.List< java.util.UUID > > upsertCallback ) {}

    /**
     * Builds the configured dense backend (inmemory | pgvector | lucene-hnsw, via {@link DenseBackend}) and
     * classifies it. Fail-closed: any {@link RuntimeException} (unknown backend name, index build failure)
     * is logged and yields {@code null}, which makes the caller abandon hybrid wiring and leave search on
     * BM25. An in-memory index is also registered as a manager so other consumers can reuse it.
     */
    private static DenseWiring buildDenseWiring( final String denseBackend, final javax.sql.DataSource ds,
                                                 final String modelCode, final Properties props,
                                                 final WikiEngine engine ) {
        try {
            final DenseBackend backend = DenseBackend.parse( denseBackend );
            final com.wikantik.search.hybrid.ChunkVectorIndex vectorIndex = backend.build( ds, modelCode, props );
            final DenseWiring wiring;
            if ( vectorIndex instanceof com.wikantik.search.hybrid.RefreshableChunkVectorIndex refreshable ) {
                wiring = new DenseWiring( vectorIndex, refreshable::reload,
                    () -> refreshable.size() == 0, refreshable::upsertChunks );
            } else {
                // pgvector keeps its HNSW index in sync via the dual-write INSERT
                // in EmbeddingRowStore.UPSERT_SQL (Task 7) — no in-memory
                // snapshot to refresh, so the bootstrap reload hook is a no-op.
                wiring = new DenseWiring( vectorIndex, () -> {}, () -> false, null );
            }
            if ( vectorIndex instanceof InMemoryChunkVectorIndex memIndex ) {
                engine.setManager( InMemoryChunkVectorIndex.class, memIndex );
            }
            return wiring;
        } catch ( final RuntimeException e ) {
            LOG.warn( "Failed to initialize {} ChunkVectorIndex (model={}); "
                + "hybrid retrieval disabled: {}", denseBackend, modelCode, e.getMessage(), e );
            return null;
        }
    }

    /**
     * Per-cache Caffeine metrics (size + hits + misses + evictions). One call per Caffeine cache the
     * application owns; tagged by short name so Prometheus / Grafana can break out hit-rate by cache.
     */
    private static void registerCaffeineMetrics( final io.micrometer.core.instrument.MeterRegistry meterRegistry,
                                                 final com.wikantik.knowledge.chunking.ContentChunkRepository chunkRepo,
                                                 final com.wikantik.search.FrontmatterMetadataCache fmCache ) {
        if ( meterRegistry == null ) {
            return;
        }
        if ( chunkRepo != null ) {
            com.wikantik.observability.CaffeineCacheMetricsBridge
                .register( meterRegistry, "chunk_text", chunkRepo.cache() );
        }
        if ( fmCache != null ) {
            com.wikantik.observability.CaffeineCacheMetricsBridge
                .register( meterRegistry, "frontmatter_metadata", fmCache.cache() );
        }
    }

    /**
     * Builds the {@link AsyncEmbeddingIndexListener} and hangs it off the chunk projector. Ordering matters:
     * the BM25 index must already be built so the same object is kept current on every save and also feeds
     * the bundle sources later.
     */
    private static void wireEmbeddingListener( final EmbeddingIndexService indexService, final String modelCode,
                                               final DenseWiring dense,
                                               final com.wikantik.search.hybrid.LuceneBm25ChunkIndex bm25Index,
                                               final com.wikantik.knowledge.chunking.ChunkProjector chunkProjector,
                                               final WikiEngine engine ) {
        final AsyncEmbeddingIndexListener listener =
            new AsyncEmbeddingIndexListener( indexService, modelCode );
        listener.setMayRun( com.wikantik.ha.Ha::isActive );
        // Backends with an in-process index (inmemory, lucene-hnsw) refresh it
        // incrementally after each embedding write. pgvector dual-writes the embedding
        // column in EmbeddingIndexService, so it needs no listener-side callback.
        if ( dense.upsertCallback() != null ) {
            listener.setPostIndexCallback( dense.upsertCallback() );
        }
        // The lexical half refreshes off the chunk text alone, so it hangs off the
        // unconditional callback rather than the post-embedding one: BM25 is what
        // retrieval degrades TO when the embedding backend is down, and it would be
        // self-defeating for that outage to freeze it as well.
        if ( bm25Index != null ) {
            listener.setChunkChangeCallback( bm25Index::upsertChunks );
        }
        chunkProjector.addPostChunkSink( listener );
        // Chunk ids removed (page delete, a save that drops chunks) or re-keyed (rename) carry no
        // content to embed: the listener runs only its index callbacks for them, on its own
        // thread, so every write to the in-process indexes stays on one thread. Their upsert
        // re-reads the ids — a missing row is evicted, a moved one picks up its new page name.
        chunkProjector.addIndexRefreshSink( listener::refreshWithoutEmbedding );
        engine.setManager( AsyncEmbeddingIndexListener.class, listener );
    }

    /**
     * Registers the bootstrap reconcile and starts it unless this node is a standby. The reconcile writes
     * embeddings and calls the embedding server, so a standby leaves it for promotion (boot-write audit
     * row B2). A start failure is logged, never propagated: hybrid retrieval stays wired.
     */
    private static BootstrapEmbeddingIndexer startBootstrap( final javax.sql.DataSource ds,
                                                             final EmbeddingIndexService indexService,
                                                             final String modelCode, final DenseWiring dense,
                                                             final WikiEngine engine ) {
        final BootstrapEmbeddingIndexer bootstrap =
            new BootstrapEmbeddingIndexer( ds, indexService, modelCode, dense.indexReloadHook() );
        bootstrap.setReloadWhen( dense.denseIndexEmpty() );
        engine.setManager( BootstrapEmbeddingIndexer.class, bootstrap );
        // The reconcile writes embeddings and calls the embedding server: a standby leaves it for promotion
        // (boot-write audit row B2).
        if ( !com.wikantik.ha.Ha.deferToPromotion( "embedding-reconcile", bootstrap::startIfNeeded ) ) {
            try {
                bootstrap.startIfNeeded();
            } catch ( final RuntimeException e ) {
                LOG.warn( "Embedding bootstrap start failed (model={}): {}", modelCode, e.getMessage(), e );
            }
        }
        return bootstrap;
    }

    /** Registers the BM25 chunk index (when built) so a lease-mode standby's catch-up can reload it. */
    private static void registerBm25Index( final WikiEngine engine,
                                           final com.wikantik.search.hybrid.LuceneBm25ChunkIndex bm25Index ) {
        if ( bm25Index != null ) {
            engine.setManager( com.wikantik.search.hybrid.LuceneBm25ChunkIndex.class, bm25Index );
        }
    }

    /**
     * Resolves {@code wikantik.bundle.bm25.enabled}: {@code true} (the value the shipped
     * {@code ini/wikantik.properties} has declared since 2026-06-18) when the property is absent
     * or blank, otherwise the parsed boolean. Package-private static so the default is
     * independently testable, mirroring {@link #resolveDenseBackend(Properties)}; unit-test
     * fixtures that must skip the BM25 build declare {@code false} in the test-jar overlay.
     */
    static boolean resolveBm25Enabled( final java.util.Properties props ) {
        final String raw = props.getProperty( "wikantik.bundle.bm25.enabled" );
        return raw == null || raw.isBlank() || Boolean.parseBoolean( raw.strip() );
    }

    /**
     * Builds the RAM BM25 chunk index when {@code wikantik.bundle.bm25.enabled} is on.
     *
     * <p>Returns {@code null} — never throws — when the feature is off or the build fails, so a
     * BM25 problem costs the lexical half of the fusion rather than the whole retrieval stack.
     * Split out of {@code buildBundleSourceMap} because the index now has a second consumer:
     * the incremental refresh wired onto {@code AsyncEmbeddingIndexListener}, which is
     * constructed earlier in startup than the bundle sources.</p>
     */
    private static com.wikantik.search.hybrid.LuceneBm25ChunkIndex buildBm25Index(
            final java.util.Properties props, final javax.sql.DataSource ds ) {
        if ( !resolveBm25Enabled( props ) ) {
            return null;
        }
        try {
            final String bm25Analyzer = props.getProperty( "wikantik.bundle.bm25.analyzer", "standard" );
            return com.wikantik.search.hybrid.LuceneBm25ChunkIndex.fromDataSource( ds,
                com.wikantik.search.hybrid.LuceneBm25ChunkIndex.analyzerFor( bm25Analyzer ) );
        } catch ( final RuntimeException e ) {
            LOG.warn( "BM25 chunk index build failed; LEXICAL/HYBRID degrade to dense-only: {}",
                e.getMessage(), e );
            return null;
        }
    }

    /**
     * Builds the per-mode context-bundle candidate source map from config + the in-scope embedder /
     * vector index / chunk repository. Always produces a DENSE entry (global top-K dense-chunk source).
     * When {@code bm25Index} is present, also populates HYBRID (dense+BM25 RRF) and LEXICAL (BM25-only
     * ranking, dense weight=0). When it is {@code null} — BM25 disabled, or its build failed — HYBRID
     * and LEXICAL stay pointing at the dense source.
     */
    private static java.util.Map< com.wikantik.api.bundle.RetrievalMode,
                                   com.wikantik.knowledge.bundle.SectionCandidateSource >
            buildBundleSourceMap(
                    final java.util.Properties props, final QueryEmbedder embedder,
                    final com.wikantik.search.hybrid.ChunkVectorIndex vectorIndex,
                    final com.wikantik.knowledge.chunking.ContentChunkRepository chunkRepo,
                    final com.wikantik.search.hybrid.LuceneBm25ChunkIndex bm25Index ) {
        final int denseTopK = com.wikantik.util.TextUtil.getIntegerProperty(
            props, "wikantik.bundle.dense.top_k", 300 );
        final com.wikantik.knowledge.bundle.DenseChunkSectionSource dense =
            new com.wikantik.knowledge.bundle.DenseChunkSectionSource( embedder, vectorIndex, chunkRepo, denseTopK );

        final java.util.Map< com.wikantik.api.bundle.RetrievalMode,
                             com.wikantik.knowledge.bundle.SectionCandidateSource > map =
            new java.util.EnumMap<>( com.wikantik.api.bundle.RetrievalMode.class );
        map.put( com.wikantik.api.bundle.RetrievalMode.DENSE, dense );
        map.put( com.wikantik.api.bundle.RetrievalMode.HYBRID, dense );   // overwritten below if BM25 builds

        // Chunk-level hybrid: the BM25 chunk index (built by buildBm25Index) wraps HYBRID/LEXICAL
        // with RRF fusion. Shipped ini default is ON; LEXICAL = dense-weight-0 fuser (BM25-only
        // ranking). The 2026-06-18 sweep (eval/bm25-chunk-spike/) found bm25=0.5/dense=1.5/rrfK=20/
        // truncate=20. Note the reported chunk count is the count AT WIRING TIME — the index is
        // maintained incrementally from there (LuceneBm25ChunkIndex.upsertChunks), so it is a
        // starting point, not a ceiling.
        if ( bm25Index != null ) {
            // Resolve each knob to a local ONCE so the log line can never drift from the wiring.
            final double bm25Weight  = com.wikantik.util.TextUtil.getDoubleProperty( props, "wikantik.bundle.bm25.bm25_weight", 0.5 );
            final double denseWeight = com.wikantik.util.TextUtil.getDoubleProperty( props, "wikantik.bundle.bm25.dense_weight", 1.5 );
            final int rrfK     = com.wikantik.util.TextUtil.getIntegerProperty( props, "wikantik.bundle.bm25.rrf_k", 20 );
            final int truncate = com.wikantik.util.TextUtil.getIntegerProperty( props, "wikantik.bundle.bm25.truncate", 20 );
            final com.wikantik.search.hybrid.HybridFuser hybridFuser =
                new com.wikantik.search.hybrid.HybridFuser( rrfK, bm25Weight, denseWeight, truncate );
            final com.wikantik.search.hybrid.HybridFuser lexicalFuser =
                new com.wikantik.search.hybrid.HybridFuser( rrfK, bm25Weight, 0.0, truncate );  // dense weight 0 → BM25-only ranking
            map.put( com.wikantik.api.bundle.RetrievalMode.HYBRID,
                new com.wikantik.knowledge.bundle.HybridChunkSectionSource(
                    embedder, vectorIndex, bm25Index, chunkRepo, hybridFuser, denseTopK,
                    shortQueryFusionFrom( props, rrfK, truncate ) ) );
            map.put( com.wikantik.api.bundle.RetrievalMode.LEXICAL,
                new com.wikantik.knowledge.bundle.HybridChunkSectionSource(
                    embedder, vectorIndex, bm25Index, chunkRepo, lexicalFuser, denseTopK, true ) );
            LOG.info( "Bundle sources: HYBRID+DENSE+LEXICAL (bm25_w={}, dense_w={}, rrfK={}, trunc={}), bm25 chunks={} at startup",
                bm25Weight, denseWeight, rrfK, truncate, bm25Index.size() );
        }
        return map;
    }

    static com.wikantik.knowledge.bundle.ShortQueryFusion shortQueryFusionFrom(
            final java.util.Properties props, final int rrfK, final int truncate ) {
        return com.wikantik.knowledge.bundle.ShortQueryFusion.from( props, rrfK, truncate );
    }

    // -----------------------------------------------------------------------
    // Retrieval-quality runner
    // -----------------------------------------------------------------------

    /**
     * Registers the {@link RetrievalQualityRunner} so the
     * {@code /admin/retrieval-quality} endpoint and the nightly schedule have
     * a backend.
     *
     * <p>{@code searchManager}, {@code pageManager}, and {@code hybridSearch}
     * are the collaborators consumed by the retriever lambda.  Each may be
     * {@code null} when the corresponding feature is disabled; the lambda
     * degrades gracefully in that case.</p>
     */
    public static void wireRetrievalQualityRunner( final Properties props,
                                                    final javax.sql.DataSource ds,
                                                    final StructuralIndexService structuralIndex,
                                                    final SearchManager searchManager,
                                                    final PageManager pageManager,
                                                    final HybridSearchService hybridSearch,
                                                    final WikiEngine engine ) {
        try {
            final RetrievalQualityDao rqDao = new RetrievalQualityDao( ds );
            final RetrievalQualityMetrics rqMetrics = RetrievalQualityMetrics.resolveAndBind();
            final DefaultRetrievalQualityRunner.Retriever retriever =
                buildRetriever( engine, searchManager, pageManager, hybridSearch );
            final DefaultRetrievalQualityRunner.CanonicalIdResolver resolver =
                slug -> structuralIndex.resolveCanonicalIdFromSlug( slug );
            final int hour = TextUtil.getIntegerProperty( props, "wikantik.retrieval.cron.hour_utc", 3 );
            @SuppressWarnings( "PMD.CloseResource" ) // ownership transferred to engine.setManager(RetrievalQualityRunner.class, ...)
            final DefaultRetrievalQualityRunner runner =
                new DefaultRetrievalQualityRunner( rqDao, retriever, resolver, rqMetrics, hour );
            engine.setManager( RetrievalQualityRunner.class, runner );

            if ( TextUtil.getBooleanProperty( props, "wikantik.retrieval.cron.enabled", true ) ) {
                runner.scheduleNightlyGated( com.wikantik.ha.Ha::isActive );
                LOG.info( "RetrievalQualityRunner registered with nightly schedule (hour={}Z)", hour );
            } else {
                LOG.info( "RetrievalQualityRunner registered (nightly schedule disabled by config)" );
            }
        } catch ( final RuntimeException e ) {
            LOG.warn( "RetrievalQualityRunner wiring failed; /admin/retrieval-quality will return 503: {}",
                e.getMessage(), e );
        }
    }

    /**
     * Bridges the live search stack to the retrieval-quality runner; see {@link RetrievalQualityRetriever}.
     * Package-private so the branch-heavy retriever can be unit tested directly.
     */
    static DefaultRetrievalQualityRunner.Retriever buildRetriever(
            final WikiEngine engine, final SearchManager searchManager,
            final PageManager pageManager, final HybridSearchService hybridSearch ) {
        return RetrievalQualityRetriever.build( engine, searchManager, pageManager, hybridSearch );
    }
}
