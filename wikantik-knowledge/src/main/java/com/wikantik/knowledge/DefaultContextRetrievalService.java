/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package com.wikantik.knowledge;

import com.wikantik.api.core.Context;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.identity.IdentityDisplay;
import com.wikantik.api.identity.PublicIdentity;
import com.wikantik.api.search.SearchResult;
import com.wikantik.api.knowledge.ContextQuery;
import com.wikantik.api.knowledge.ContextRetrievalService;
import com.wikantik.api.knowledge.MetadataValue;
import com.wikantik.api.knowledge.PageList;
import com.wikantik.api.knowledge.PageListFilter;
import com.wikantik.api.knowledge.RetrievalResult;
import com.wikantik.api.knowledge.RelatedPage;
import com.wikantik.api.knowledge.RetrievedChunk;
import com.wikantik.api.knowledge.RetrievedPage;
import com.wikantik.api.managers.PageManager;
import com.wikantik.auth.subsystem.AuthSubsystemBridge;
import com.wikantik.page.subsystem.PageSubsystemBridge;
import com.wikantik.knowledge.chunking.ContentChunkRepository;
import com.wikantik.knowledge.retrieval.ContributingChunkAssembler;
import com.wikantik.api.pagegraph.ClusterPath;
import com.wikantik.api.pagegraph.PageDescriptor;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.wikantik.pagegraph.subsystem.PageGraphSubsystemBridge;
import com.wikantik.knowledge.retrieval.PageListEngine;
import com.wikantik.knowledge.retrieval.RelatedPagesFinder;
import com.wikantik.search.FrontmatterMetadataCache;
import com.wikantik.search.SearchManager;
import com.wikantik.search.hybrid.ChunkVectorIndex;
import com.wikantik.search.hybrid.HybridSearchService;
import com.wikantik.search.hybrid.ScoredChunk;
import com.wikantik.util.WikiPageUrls;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Composes the retrieval singletons into the agent-facing contract defined
 * by {@link ContextRetrievalService}. Thread-safe and stateless; constructed
 * once at engine boot.
 *
 * <p>Dependencies are pulled from the engine in
 * {@link #fromEngine(Engine)} so the constructor stays trivially testable
 * with fakes.</p>
 */
public final class DefaultContextRetrievalService implements ContextRetrievalService {

    private static final Logger LOG = LogManager.getLogger( DefaultContextRetrievalService.class );

    private final Engine engine;
    private final SearchManager searchManager;
    private final HybridSearchService hybridSearch;
    private final PageManager pageManager;
    private final String publicBaseUrl;
    private final com.wikantik.api.ontology.OntologyQueryService ontologyQuery;
    private final RelatedPagesFinder relatedPagesFinder;
    private final PageListEngine pageListEngine;
    private final ContributingChunkAssembler contributingChunkAssembler;
    private final Supplier< PublicIdentity > publicIdentity;

    /**
     * Starts a {@link Builder}; every collaborator except {@code engine}, {@code searchManager} and
     * {@code pageManager} is optional and may be left unset or {@code null}.
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Collects the service's ten-odd collaborators by name instead of by position -- most are
     * optional {@code null}s, and a positional list of that many same-looking references is easy to
     * transpose silently. {@link #build()} applies the same required-dependency checks the
     * constructor always did.
     */
    public static final class Builder {
        private Engine engine;
        private SearchManager searchManager;
        private HybridSearchService hybridSearch;
        private ChunkVectorIndex chunkIndex;
        private ContentChunkRepository chunkRepo;
        private com.wikantik.search.embedding.PageEmbeddingSimilarity pageSimilarity;
        private PageManager pageManager;
        private FrontmatterMetadataCache fmCache;
        private String publicBaseUrl;
        private com.wikantik.api.ontology.OntologyQueryService ontologyQuery;
        private Supplier< PublicIdentity > publicIdentity;

        private Builder() { }

        public Builder engine( final Engine engine ) { this.engine = engine; return this; }
        public Builder searchManager( final SearchManager searchManager ) { this.searchManager = searchManager; return this; }
        public Builder hybridSearch( final HybridSearchService hybridSearch ) { this.hybridSearch = hybridSearch; return this; }
        public Builder chunkIndex( final ChunkVectorIndex chunkIndex ) { this.chunkIndex = chunkIndex; return this; }
        public Builder chunkRepo( final ContentChunkRepository chunkRepo ) { this.chunkRepo = chunkRepo; return this; }
        public Builder pageSimilarity( final com.wikantik.search.embedding.PageEmbeddingSimilarity pageSimilarity ) {
            this.pageSimilarity = pageSimilarity; return this;
        }
        public Builder pageManager( final PageManager pageManager ) { this.pageManager = pageManager; return this; }
        public Builder fmCache( final FrontmatterMetadataCache fmCache ) { this.fmCache = fmCache; return this; }
        public Builder publicBaseUrl( final String publicBaseUrl ) { this.publicBaseUrl = publicBaseUrl; return this; }
        public Builder ontologyQuery( final com.wikantik.api.ontology.OntologyQueryService ontologyQuery ) {
            this.ontologyQuery = ontologyQuery; return this;
        }

        /**
         * @param publicIdentity resolves a page's stored author to its display name at call time (a supplier because
         *        the Auth subsystem is built after this service's collaborators); unset or {@code null} leaves authors
         *        exactly as stored and is meant only for tests that do not exercise names
         */
        public Builder publicIdentity( final Supplier< PublicIdentity > publicIdentity ) {
            this.publicIdentity = publicIdentity; return this;
        }

        /** @throws IllegalArgumentException if engine, searchManager or pageManager is unset */
        public DefaultContextRetrievalService build() {
            return new DefaultContextRetrievalService( this );
        }
    }

    private DefaultContextRetrievalService( final Builder b ) {
        final Engine engine = b.engine;
        final SearchManager searchManager = b.searchManager;
        final HybridSearchService hybridSearch = b.hybridSearch;
        final PageManager pageManager = b.pageManager;
        final String publicBaseUrl = b.publicBaseUrl;
        final com.wikantik.api.ontology.OntologyQueryService ontologyQuery = b.ontologyQuery;
        final Supplier< PublicIdentity > publicIdentity = b.publicIdentity;
        if ( engine == null ) throw new IllegalArgumentException( "engine required" );
        if ( searchManager == null ) throw new IllegalArgumentException( "searchManager required" );
        if ( pageManager == null ) throw new IllegalArgumentException( "pageManager required" );
        // hybridSearch, chunkIndex, chunkRepo, pageSimilarity, fmCache
        // all nullable: the service degrades rather than failing when optional deps are absent.
        this.engine = engine;
        this.searchManager = searchManager;
        this.hybridSearch = hybridSearch;
        this.pageManager = pageManager;
        this.publicBaseUrl = publicBaseUrl == null ? "" : publicBaseUrl;
        // Optional: when present (and the flag enabled at the wiring site), the query is
        // expanded with ontology-derived terms before search. Null = no expansion.
        this.ontologyQuery = ontologyQuery;
        this.publicIdentity = publicIdentity == null ? () -> null : publicIdentity;
        this.relatedPagesFinder = new RelatedPagesFinder( b.pageSimilarity, name -> pageStillExists( pageManager, name ) );
        this.pageListEngine = new PageListEngine( pageManager, b.fmCache,
            ( page, meta ) -> buildRetrievedPage( page, meta, 0.0, List.of(), List.of() ), this.publicIdentity,
            indexedInlineTags( engine ) );
        this.contributingChunkAssembler = new ContributingChunkAssembler( b.chunkIndex, b.chunkRepo, hybridSearch,
            () -> com.wikantik.livevalues.LiveValuesLookup.of( engine ) );
    }

    private static boolean pageStillExists( final PageManager pm, final String name ) {
        try {
            return pm.pageExists( name );
        } catch ( final com.wikantik.api.exceptions.ProviderException e ) {
            LOG.warn( "pageExists failed for related page '{}' — dropping it: {}", name, e.getMessage() );
            return false;
        }
    }

    /**
     * Page name to the structural index's inline tags; empty when the index is absent, does not hold the page, or holds a
     * different page under the same canonical id. The first non-null index is memoised (a null is never cached: the index
     * can wire after this service is built), so the bridge is not re-resolved per page.
     */
    static Function< String, Optional< List< String > > > indexedInlineTags(
            final Supplier< StructuralIndexService > indexSupplier ) {
        final AtomicReference< StructuralIndexService > memo = new AtomicReference<>();
        return name -> {
            StructuralIndexService index = memo.get();
            if ( index == null ) {
                index = indexSupplier.get();
                if ( index == null ) {
                    return Optional.empty();
                }
                memo.set( index );
            }
            final StructuralIndexService idx = index;
            return idx.resolveCanonicalIdFromSlug( name ).flatMap( idx::getByCanonicalId )
                    .filter( d -> name.equals( d.slug() ) )
                    .map( PageDescriptor::inlineTags );
        };
    }

    private static Function< String, Optional< List< String > > > indexedInlineTags( final Engine engine ) {
        if ( engine == null ) {
            return name -> Optional.empty();
        }
        return indexedInlineTags( () -> PageGraphSubsystemBridge.fromLegacyEngine( engine ).structuralIndexService() );
    }

    /**
     * Convenience factory pulling every dependency from the engine. Returns
     * {@code null} if the engine has no {@link PageManager}, since without
     * pages there is nothing to retrieve.
     */
    public static DefaultContextRetrievalService fromEngine( final Engine engine ) {
        final PageManager pm = PageSubsystemBridge.fromLegacyEngine( engine ).pages();
        if ( pm == null ) return null;
        final SearchManager sm = com.wikantik.search.subsystem.SearchSubsystemBridge.fromLegacyEngine( engine ).searchManager();
        if ( sm == null ) return null;
        // Phase 1 / Phase 8: Knowledge-flavored services from KnowledgeSubsystem; Search-
        // flavored services from SearchSubsystem. Both bridges prefer the typed
        // subsystem record and fall back to engine.getManager() in test fixtures.
        final com.wikantik.knowledge.subsystem.KnowledgeSubsystem.Services kg =
            com.wikantik.knowledge.subsystem.KnowledgeSubsystemBridge.fromLegacyEngine( engine );
        final com.wikantik.search.subsystem.SearchSubsystem.Services search =
            com.wikantik.search.subsystem.SearchSubsystemBridge.fromLegacyEngine( engine );
        return builder()
            .engine( engine )
            .searchManager( sm )
            .hybridSearch( search.hybridSearch() )
            .chunkIndex( search.chunkVectorIndex() )
            .chunkRepo( kg.contentChunkRepository() )
            .pageSimilarity( search.pageSimilarity() )
            .pageManager( pm )
            .fmCache( search.frontmatterMetadataCache() )
            .publicBaseUrl( publicBaseUrl( engine ) )
            .ontologyQuery( ontologyQueryFor( engine ) )
            .publicIdentity( () -> AuthSubsystemBridge.fromLegacyEngine( engine ).publicIdentity() )
            .build();
    }

    /**
     * Builds the ontology query-expansion service, but only when
     * {@code wikantik.search.ontologyExpansion.enabled=true} and the materialized
     * ontology is available. Returns {@code null} otherwise (the default — no expansion).
     */
    private static com.wikantik.api.ontology.OntologyQueryService ontologyQueryFor( final Engine engine ) {
        final java.util.Properties props = engine.getWikiProperties();
        final boolean enabled = props != null && Boolean.parseBoolean(
            props.getProperty( "wikantik.search.ontologyExpansion.enabled", "false" ) );
        if ( !enabled ) {
            return null;
        }
        final com.wikantik.ontology.runtime.OntologyRebuildCoordinator coord =
            com.wikantik.pagegraph.subsystem.PageGraphSubsystemBridge
                .fromLegacyEngine( engine ).ontologyRebuildCoordinator();
        if ( coord == null || coord.modelManager() == null ) {
            return null;
        }
        return new com.wikantik.ontology.JenaOntologyQueryService( coord.modelManager() );
    }

    /** Appends ontology-derived expansion terms to the query when the service is present. */
    private String expandWithOntology( final String q ) {
        if ( ontologyQuery == null || q == null ) {
            return q;
        }
        final java.util.List< String > extra = ontologyQuery.expandQuery( q );
        if ( extra.isEmpty() ) {
            return q;
        }
        LOG.debug( "ontology expansion added {} term(s) to the query", extra.size() );
        return q + " " + String.join( " ", extra );
    }

    @Override
    public RetrievalResult retrieve( final ContextQuery query ) {
        return retrieve( query, null );
    }

    @Override
    public RetrievalResult retrieve( final ContextQuery query, final Context caller ) {
        if ( query == null ) throw new IllegalArgumentException( "query required" );

        // BM25 filters by this context's session: the caller's when given, else a session-less (guest) context.
        final Context ctx = caller != null ? caller : buildContext();
        final String effectiveQuery = expandWithOntology( query.query() );
        final Collection< SearchResult > bm25;
        try {
            bm25 = searchManager.findPages( effectiveQuery, ctx );
        } catch ( final Exception e ) {
            // ParseException-rooted failures are client-class (malformed query
            // from the caller). Log without a stack trace to keep operator logs
            // clean. Anything else is server-class — keep the trace.
            if ( isQueryParseFailure( e ) ) {
                LOG.warn( "BM25 search rejected malformed query: {}", e.getMessage() );
            } else {
                LOG.warn( "BM25 search failed: {}", e.getMessage(), e );
            }
            return new RetrievalResult( query.query(), List.of(), 0 );
        }
        final RerankPipelineResult pipeline = applyHybridRerank( query.query(), bm25 );
        final List< SearchResult > ordered = pipeline.ordered();
        // Plumb the first dense scan's chunks down so fetchContributingChunks
        // can skip its second full-corpus scan when the first one already
        // produced enough material. Empty Optional → fall through to the
        // current path (re-embed + topKChunks).
        final Map< String, List< RetrievedChunk > > chunksByPage =
            contributingChunkAssembler.fetchContributingChunks(
                query.query(), ordered, query.chunksPerPage(), pipeline.reusableChunks() );

        // Select the returned pages first, then look up related pages for those alone: each lookup is a
        // full scan of every page centroid, and BM25 can match most of the corpus, so computing them for
        // every match would cost a corpus-sized scan per hit (per typeahead keystroke, on /api/search).
        final PageListFilter f = query.filter();
        final List< SearchResult > kept = new ArrayList<>();
        final List< Map< String, Object > > keptMeta = new ArrayList<>();
        for ( final SearchResult sr : ordered ) {
            final Page page = sr.getPage();
            if ( page == null ) continue;
            final Map< String, Object > meta = pageListEngine.metadataFor( page );
            if ( f != null && !pageListEngine.matchesFilter( page, meta, f ) ) continue;
            kept.add( sr );
            keptMeta.add( meta );
            if ( kept.size() >= query.maxPages() ) break;
        }
        final List< String > keptNames = new ArrayList<>( kept.size() );
        for ( final SearchResult sr : kept ) keptNames.add( sr.getPage().getName() );
        final Map< String, List< RelatedPage > > relatedByPage = relatedPagesFinder.fetchRelatedPagesBatch( keptNames );

        final List< RetrievedPage > pages = new ArrayList<>( kept.size() );
        for ( int i = 0; i < kept.size(); i++ ) {
            final SearchResult sr = kept.get( i );
            final Page page = sr.getPage();
            pages.add( buildRetrievedPage(
                page,
                keptMeta.get( i ),
                sr.getScore(),
                chunksByPage.getOrDefault( page.getName(), List.of() ),
                relatedByPage.getOrDefault( page.getName(), List.of() ) ) );
        }
        return new RetrievalResult( query.query(), pages, ordered.size() );
    }

    private Context buildContext() {
        final Page anchor = pageManager.getPage( "Main" );
        if ( anchor == null ) return null;
        try {
            return com.wikantik.api.spi.Wiki.context().create( engine, anchor );
        } catch ( final Exception e ) {
            LOG.info( "WikiContext build failed for retrieval — returning null context: {}", e.getMessage() );
            return null;
        }
    }

    /**
     * Holds the rerank-pipeline outputs that {@link #retrieve} needs: the
     * reordered {@link SearchResult} list plus the raw dense chunks the
     * hybrid pass produced (so {@link #fetchContributingChunks} can reuse
     * them and skip its second full-corpus scan).
     */
    private record RerankPipelineResult(
        List< SearchResult > ordered,
        Optional< List< ScoredChunk > > reusableChunks
    ) {}

    private RerankPipelineResult applyHybridRerank( final String query,
                                                    final Collection< SearchResult > bm25 ) {
        final List< SearchResult > asList = new ArrayList<>( bm25 == null ? List.of() : bm25 );
        if ( hybridSearch == null || !hybridSearch.isEnabled() ) {
            return new RerankPipelineResult( asList, Optional.empty() );
        }
        final List< String > names = new ArrayList<>();
        final Map< String, SearchResult > byName = new LinkedHashMap<>();
        for ( final SearchResult sr : asList ) {
            if ( sr.getPage() == null ) continue;
            names.add( sr.getPage().getName() );
            byName.putIfAbsent( sr.getPage().getName(), sr );
        }
        final com.wikantik.search.hybrid.RerankOutcome rerankOut =
            hybridSearch.rerankWithChunks( query, names );
        final List< String > fused = rerankOut.fusedPageNames();
        if ( fused.equals( names ) ) {
            return new RerankPipelineResult( asList, rerankOut.denseChunks() );
        }
        final List< SearchResult > out = new ArrayList<>( fused.size() );
        for ( final String name : fused ) {
            final SearchResult existing = byName.get( name );
            if ( existing != null ) { out.add( existing ); continue; }
            // Metadata-free: the page is wrapped in DenseOnlySearchResult, which exposes only
            // getPage()/getScore()/getContexts(), and consumers read getPage().getName().
            // 2.9% of the refreshMetadata cost in the 2026-09-25 JFR.
            final Page p = pageManager.getPageWithoutMetadata(
                name, com.wikantik.api.providers.PageProvider.LATEST_VERSION );
            if ( p == null ) continue;
            out.add( new DenseOnlySearchResult( p ) );
        }
        return new RerankPipelineResult( out, rerankOut.denseChunks() );
    }

    /** Mirrors the DenseOnlySearchResult in SearchResource. */
    private static final class DenseOnlySearchResult implements SearchResult {
        private final Page page;
        DenseOnlySearchResult( final Page p ) { this.page = p; }
        @Override public Page getPage() { return page; }
        @Override public int getScore() { return 0; }
        @Override public String[] getContexts() { return new String[ 0 ]; }
    }

    @Override
    public RetrievedPage getPage( final String pageName ) {
        if ( pageName == null || pageName.isBlank() ) return null;
        final Page page = pageManager.getPage( pageName );
        if ( page == null ) return null;
        return buildRetrievedPage( page, pageListEngine.metadataFor( page ), 0.0, List.of(), List.of() );
    }

    /**
     * Builds a {@link RetrievedPage} from the given page + its parsed
     * frontmatter, filling in URL, summary, cluster, tags, author, and
     * lastModified from the canonical sources. Callers supply score,
     * contributing chunks, and related pages for their context.
     */
    private RetrievedPage buildRetrievedPage(
            final Page page,
            final Map< String, Object > meta,
            final double score,
            final List< RetrievedChunk > chunks,
            final List< RelatedPage > related ) {
        return new RetrievedPage(
            page.getName(),
            buildUrl( page.getName() ),
            score,
            PageListEngine.stringOrEmpty( meta.get( "summary" ) ),
            // The primary membership: RetrievedPage.cluster is single-valued and drives display.
            ClusterPath.primary( meta.get( "cluster" ) ),
            PageListEngine.stringList( meta.get( "tags" ) ),
            chunks,
            related,
            IdentityDisplay.ofAuthor( publicIdentity.get(), page.getAuthor() ),
            page.getLastModified(),
            meta.get( "derived_from" ) != null );
    }

    private String buildUrl( final String pageName ) {
        return WikiPageUrls.page( WikiPageUrls.base( null, publicBaseUrl ), pageName );
    }

    /**
     * The origin result links are built on: {@code wikantik.baseURL}, else the servlet context path
     * ({@link Engine#getBaseURL()} — never an origin), which yields site-relative links.
     */
    static String publicBaseUrl( final Engine engine ) {
        return WikiPageUrls.base( engine.getWikiProperties(), engine.getBaseURL() );
    }

    @Override
    public PageList listPages( final PageListFilter filter, final java.util.function.Predicate< String > viewable ) {
        return pageListEngine.listPages( filter, viewable );
    }

    @Override
    public List< MetadataValue > listMetadataValues( final String field, final java.util.function.Predicate< String > viewable ) {
        if ( field == null || field.isBlank() ) return List.of();
        final Collection< Page > allPages;
        try {
            allPages = pageManager.getAllPages();
        } catch ( final ProviderException e ) {
            LOG.warn( "getAllPages failed: {}", e.getMessage(), e );
            return List.of();
        }
        final Map< String, Integer > counts = new LinkedHashMap<>();
        for ( final Page page : allPages ) {
            if ( !viewable.test( page.getName() ) ) continue; // its frontmatter is not the caller's to see
            final Object raw = pageListEngine.metadataFor( page ).get( field );
            if ( raw == null ) continue;
            if ( raw instanceof List< ? > listVal ) {
                for ( final Object v : listVal ) {
                    if ( v != null ) counts.merge( v.toString(), 1, Integer::sum );
                }
            } else {
                counts.merge( raw.toString(), 1, Integer::sum );
            }
        }
        return counts.entrySet().stream()
            .map( e -> new MetadataValue( e.getKey(), e.getValue() ) )
            .sorted( ( a, b ) -> Integer.compare( b.count(), a.count() ) )
            .toList();
    }

    /** True iff this exception (or any cause) is a Lucene query-parse failure. */
    private static boolean isQueryParseFailure( final Throwable t ) {
        for ( Throwable c = t; c != null; c = c.getCause() ) {
            if ( c instanceof org.apache.lucene.queryparser.classic.ParseException ) return true;
        }
        return false;
    }
}
