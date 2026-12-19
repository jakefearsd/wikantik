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
package com.wikantik.search.embedding;

import javax.sql.DataSource;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Page-to-page similarity from the dense retrieval embeddings: each page is represented by the
 * centroid of its chunk vectors (see {@link PageCentroidLoader}), and pages are ranked by cosine
 * similarity of those centroids. This backs the reader's "Similar pages" panel and deliberately does
 * not touch the Knowledge Graph.
 *
 * <p>The centroid map is cached for {@link #CACHE_TTL}; with ~1.5k pages at 1024 dimensions it is a
 * few MB. Each page's ranking (its top {@link #MAX_CANDIDATES_EXAMINED} neighbours) is computed on
 * first use and memoised in that snapshot, because it depends only on the page and the centroids:
 * context retrieval asks for every result page on every request, and re-scoring the whole corpus each
 * time was 44% of all CPU in the 2026-11-13 soak profile. The caller's {@code accept} filter and
 * {@code limit} still apply per call. An empty load (no embeddings yet) or a failed load is retried
 * after {@link #RETRY_TTL}, and a failed refresh keeps serving the previous centroids.
 *
 * <p>Stale-while-revalidate: once a non-empty snapshot exists, an expired one is still served while exactly
 * one refresh runs on a background daemon thread, so no reader ever waits for the ~600 ms reload (the
 * 2026-12-18 profile saw 22 callers blocked for 445 ms on average every ten minutes). Only the very first
 * load, or a load after an empty one, has nothing to serve and so blocks (concurrent first callers share
 * one load). A failed refresh keeps the previous snapshot, logs at WARN, and is retried after
 * {@link #RETRY_TTL}; staleness is therefore bounded by the retry cadence, never unbounded silence.
 */
public class PageEmbeddingSimilarity implements AutoCloseable {

    /** How long a loaded centroid snapshot is served before it is refreshed in the background. */
    static final Duration CACHE_TTL = CentroidSnapshotCache.CACHE_TTL;

    /** How long an empty or failed load is remembered before the next attempt. */
    static final Duration RETRY_TTL = CentroidSnapshotCache.RETRY_TTL;

    /** Upper bound on ranked candidates passed to the accept filter per query. */
    static final int MAX_CANDIDATES_EXAMINED = 200;

    /** A page name with its cosine similarity to the query page. */
    public record ScoredPage( String name, double score ) {}

    private final CentroidSnapshotCache snapshots;
    private final AtomicLong rankingsComputed = new AtomicLong();

    public PageEmbeddingSimilarity( final DataSource dataSource, final String modelCode ) {
        this( dataSource, modelCode, System::nanoTime );
    }

    PageEmbeddingSimilarity( final DataSource dataSource, final String modelCode, final LongSupplier nanoClock ) {
        this( dataSource, modelCode, nanoClock, null );
    }

    /** {@code refreshExecutor} null means a private daemon executor, closed with {@link #close()}. */
    PageEmbeddingSimilarity( final DataSource dataSource, final String modelCode, final LongSupplier nanoClock,
                             final Executor refreshExecutor ) {
        this( loaderFor( dataSource, modelCode ), nanoClock, refreshExecutor );
    }

    PageEmbeddingSimilarity( final Supplier< Map< String, float[] > > loader, final LongSupplier nanoClock,
                             final Executor refreshExecutor ) {
        this.snapshots = new CentroidSnapshotCache( loader, nanoClock, refreshExecutor );
    }

    private static Supplier< Map< String, float[] > > loaderFor( final DataSource dataSource, final String modelCode ) {
        if ( dataSource == null ) throw new IllegalArgumentException( "dataSource must not be null" );
        if ( modelCode == null || modelCode.isBlank() ) {
            throw new IllegalArgumentException( "modelCode must not be blank" );
        }
        return new PageCentroidLoader( dataSource, modelCode )::load;
    }

    /** Stops the background refresh thread (engine shutdown). */
    @Override
    public void close() {
        snapshots.close();
    }

    /** True iff at least one page has an embedded chunk for the active model. */
    public boolean isReady() {
        return !snapshots.current().centroids().isEmpty();
    }

    /**
     * Returns up to {@code limit} pages most similar to {@code pageName}, best first. The query page
     * is never included; candidates failing {@code accept} (e.g. not viewable, no longer existing)
     * are skipped and the limit is filled from further down the ranking, examining at most
     * {@link #MAX_CANDIDATES_EXAMINED} candidates. Empty when the page has no embedded chunks.
     */
    public List< ScoredPage > similarTo( final String pageName, final int limit, final Predicate< String > accept ) {
        if ( pageName == null || pageName.isBlank() || limit <= 0 ) return List.of();
        final CentroidSnapshotCache.Snapshot snap = snapshots.current();
        final float[] query = snap.centroids().get( pageName );
        if ( query == null ) return List.of();

        final List< ScoredPage > ranked = snap.rankings().computeIfAbsent( pageName,
            name -> rank( name, query, snap.centroids() ) );
        final List< ScoredPage > out = new ArrayList<>( Math.min( limit, ranked.size() ) );
        for ( int i = 0; i < ranked.size() && out.size() < limit; i++ ) {
            final ScoredPage candidate = ranked.get( i );
            if ( accept == null || accept.test( candidate.name() ) ) out.add( candidate );
        }
        return out;
    }

    /** The query page's top {@link #MAX_CANDIDATES_EXAMINED} neighbours by centroid cosine, best first. */
    private List< ScoredPage > rank( final String pageName, final float[] query, final Map< String, float[] > centroids ) {
        rankingsComputed.incrementAndGet();
        final List< ScoredPage > ranked = new ArrayList<>( centroids.size() );
        for ( final Map.Entry< String, float[] > e : centroids.entrySet() ) {
            if ( e.getKey().equals( pageName ) || e.getValue().length != query.length ) continue;
            ranked.add( new ScoredPage( e.getKey(), PageCentroidLoader.dot( query, e.getValue() ) ) );
        }
        ranked.sort( ( a, b ) -> Double.compare( b.score(), a.score() ) );
        return List.copyOf( ranked.subList( 0, Math.min( ranked.size(), MAX_CANDIDATES_EXAMINED ) ) );
    }

    /** Test seam: whether a background refresh is running. */
    boolean refreshInFlight() {
        return snapshots.refreshInFlight();
    }

    /** Test seam: how many full rankings have been computed. */
    long rankingsComputed() {
        return rankingsComputed.get();
    }
}
