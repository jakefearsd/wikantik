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
package com.wikantik.pagegraph.spine;

import com.github.f4b6a3.ulid.UlidCreator;
import com.wikantik.api.core.Page;
import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.api.frontmatter.ParsedPage;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.pagegraph.ClusterDetails;
import com.wikantik.api.pagegraph.ClusterSummary;
import com.wikantik.api.pagegraph.IndexHealth;
import com.wikantik.api.pagegraph.ClusterPath;
import com.wikantik.api.pagegraph.PageDescriptor;
import com.wikantik.api.pagegraph.PageTitleLookup;
import com.wikantik.api.pagegraph.PageType;
import com.wikantik.api.pagegraph.Sitemap;
import com.wikantik.api.pagegraph.StructuralConflict;
import com.wikantik.api.pagegraph.StructuralFilter;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.wikantik.api.pagegraph.TagSummary;
import com.wikantik.api.pagegraph.Verification;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * Default implementation of {@link StructuralIndexService}. Maintains an in-memory
 * {@link StructuralProjection} rebuilt on startup and updated incrementally via
 * {@link StructuralIndexEventListener}. Writes canonical-id state through
 * {@link PageCanonicalIdsDao} for durability and rename-stability.
 *
 * <p>This service never edits page text. Pages missing {@code canonical_id} frontmatter get a
 * synthesised ULID assigned in memory only (not written to disk); they surface in
 * {@link IndexHealth#unclaimedCanonicalIds} so authors can backfill.</p>
 */
public class DefaultStructuralIndexService implements StructuralIndexService {

    private static final Logger LOG = LogManager.getLogger( DefaultStructuralIndexService.class );

    private final PageManager pageManager;
    private final PageCanonicalIdsDao dao;
    private final ConfidenceComputer confidenceComputer;
    private final StructuralIndexMetrics metrics;

    private final AtomicReference< StructuralProjection > current =
            new AtomicReference<>( new StructuralProjectionBuilder().build() );
    private volatile IndexHealth health = new IndexHealth(
            IndexHealth.Status.DOWN, 0, 0, null, null, 0L, 0L );
    private volatile int unclaimed = 0;
    private volatile List< StructuralConflict > conflicts = List.of();
    /** {@code page_verification} rows in memory, loaded at rebuild (DB fallback until then). */
    private final VerificationStore verifications;

    /** Full-fidelity ctor — used by the production WikiEngine bootstrap. */
    public DefaultStructuralIndexService( final PageManager pageManager,
                                          final PageCanonicalIdsDao dao,
                                          final PageVerificationDao verificationDao,
                                          final ConfidenceComputer confidenceComputer,
                                          final StructuralIndexMetrics metrics ) {
        this.pageManager        = pageManager;
        this.dao                = dao;
        this.verifications      = new VerificationStore( verificationDao );
        this.confidenceComputer = confidenceComputer == null
                ? new ConfidenceComputer( name -> false ) : confidenceComputer;
        this.metrics            = metrics == null ? new StructuralIndexMetrics() : metrics;
        this.sharers            = new CanonicalIdSharers( pageManager, dao );
    }

    /**
     * The confidence computer this index scores verification with — carrying the operator's
     * {@code wikantik.verification.stale_days} window and trusted-author predicate. Never null.
     * Exposed so the subsystem factory can publish it on {@code PageGraphSubsystem.Services}
     * without a manager-registry lookup.
     */
    public ConfidenceComputer confidenceComputer() {
        return confidenceComputer;
    }

    /** Three-arg ctor without explicit metrics. */
    public DefaultStructuralIndexService( final PageManager pageManager,
                                          final PageCanonicalIdsDao dao,
                                          final StructuralIndexMetrics metrics ) {
        this( pageManager, dao, /* verificationDao */ null, /* confidenceComputer */ null, metrics );
    }

    /** Convenience constructor for tests — no verification, no-op metrics. */
    public DefaultStructuralIndexService( final PageManager pageManager,
                                          final PageCanonicalIdsDao dao ) {
        this( pageManager, dao, /* verificationDao */ null, /* confidenceComputer */ null,
                new StructuralIndexMetrics() );
    }

    /** Title/alias bookkeeping for {@link #titleLookup()}. */
    private final TitleIndexState titles = new TitleIndexState();

    /** Finds other live pages carrying a deleted page's canonical_id. */
    private final CanonicalIdSharers sharers;

    /** Told when a true delete retires a canonical_id. */
    private final PageRetirementListeners retirementListeners = new PageRetirementListeners();

    /** Bumped on every change to the projection (rebuild and incremental save/rename/delete). */
    private final AtomicLong revision = new AtomicLong();

    /**
     * Whether canonical-id and verification rows may be written (blue/green stage C): {@code Ha::mayWrite} in
     * production, so a standby builds the index in memory only. Checked per page.
     */
    private volatile BooleanSupplier persistAllowed = () -> true;

    /**
     * Rows indexed while persisting was not allowed, and the vouch for the projection: what promotion's deferred
     * persist writes without a rebuild. Guarded by this.
     */
    private final DeferredSpineRows deferredRows = new DeferredSpineRows();

    /** Passes what is read to the record of page bodies, when one is installed. */
    private final BodyTracking bodies = new BodyTracking();

    /** Installs the record of page bodies; {@code null} removes it. */
    public void setBodyTracker( final PageBodyTracker tracker ) {
        bodies.install( tracker );
    }

    /** Installs the persist gate; the default always allows. */
    public void setPersistAllowed( final BooleanSupplier allowed ) {
        this.persistAllowed = java.util.Objects.requireNonNull( allowed, "allowed" );
    }

    @Override
    public synchronized void rebuild() {
        final Instant start = Instant.now();
        deferredRows.rebuildStarted();
        this.health = new IndexHealth( IndexHealth.Status.REBUILDING,
                current.get().pageCount(), unclaimed, start, null, 0L, 0L );

        final StructuralProjectionBuilder builder = new StructuralProjectionBuilder();
        final BodyTracking.Rebuild bodyCheck = bodies.rebuild();
        Collection< Page > pages;
        try {
            pages = pageManager.getAllPages();
        } catch ( final Exception e ) {
            LOG.warn( "rebuild() could not enumerate pages: {}", e.getMessage(), e );
            this.health = new IndexHealth( IndexHealth.Status.DEGRADED, 0, 0, start, Instant.now(), 0L, 0L );
            return;
        }

        // Parse pages, record canonical_ids.
        final List< StructuralConflict > foundConflicts = new ArrayList<>();
        final Map< String, List< String > > nextAliases = new HashMap<>();
        int missing = 0;
        int indexed = 0;
        int failed = 0;

        for ( final Page p : pages ) {
            try {
                final String text = PageTextReads.text( pageManager, p );
                failed += PageTextReads.failures( text );
                final ParsedPage parsed = FrontmatterParser.parse( PageTextReads.orEmpty( text ) );
                final Map< String, Object > fm = parsed.metadata();

                String canonicalId = SpineFrontmatter.asString( fm.get( "canonical_id" ) );
                bodyCheck.page( p, canonicalId, text );
                final boolean authored = canonicalId != null && !canonicalId.isBlank();
                if ( !authored ) {
                    canonicalId = UlidCreator.getUlid().toString();
                    missing++;
                    foundConflicts.add( new StructuralConflict(
                            p.getName(), null, StructuralConflict.Kind.MISSING_CANONICAL_ID,
                            "page indexed under synthesised id " + canonicalId
                              + " — add canonical_id to frontmatter to make this stable" ) );
                }

                final PageDescriptor descriptor = toDescriptor( canonicalId, p, fm, parsed.body() );
                builder.addPage( descriptor );
                nextAliases.put( canonicalId, TitleIndexState.aliasesOf( fm ) );

                // Only persist canonical_ids authored in frontmatter. Synthesised IDs live
                // in memory until an author (or the save-time validator) writes them to disk —
                // otherwise every restart would churn fresh rows into the DB.
                if ( authored ) {
                    persistCanonicalId( descriptor, fm );
                }

                indexed++;
            } catch ( final Exception e ) {
                failed++;
                LOG.warn( "rebuild(): failed to index page {}: {}", p.getName(), e.getMessage() );
                bodyCheck.page( p, null, null );
            }
        }
        bodyCheck.finish();

        verifications.reload();
        final StructuralProjection projection = builder.build();
        current.set( projection );
        revision.incrementAndGet();
        titles.onRebuilt( nextAliases );
        this.unclaimed = missing;
        // Per-page defects found while parsing, plus the taxonomy defects only visible
        // once every page has been indexed (duplicate/headless/orphan clusters).
        foundConflicts.addAll( projection.structuralConflicts() );
        this.conflicts = List.copyOf( foundConflicts );

        final Instant finish = Instant.now();
        final long durationMs = finish.toEpochMilli() - start.toEpochMilli();
        this.health = new IndexHealth( IndexHealth.Status.UP, indexed, missing,
                start, finish, durationMs, 0L );
        deferredRows.rebuildCompleted( failed );
        metrics.update( snapshot(), health );
        metrics.recordRebuildMillis( durationMs );
        LOG.info( "Structural index rebuilt: {} pages indexed ({} without canonical_id), in {} ms",
                  indexed, missing, durationMs );
    }

    @Override
    public List< ClusterSummary > listClusters() { return current.get().listClusters(); }

    @Override
    public Optional< ClusterDetails > getCluster( final String name ) {
        return current.get().getCluster( name );
    }

    @Override
    public List< TagSummary > listTags( final int minPages ) { return current.get().listTags( minPages ); }

    @Override
    public List< PageDescriptor > listPagesByType( final PageType type ) {
        return current.get().listPagesByType( type );
    }

    @Override
    public List< PageDescriptor > listPagesByFilter( final StructuralFilter filter ) {
        return current.get().listPagesByFilter( filter );
    }

    @Override
    public Sitemap sitemap() { return current.get().sitemap(); }

    @Override
    public Optional< PageDescriptor > getByCanonicalId( final String canonicalId ) {
        return current.get().getByCanonicalId( canonicalId );
    }

    @Override
    public Optional< String > resolveSlugFromCanonicalId( final String canonicalId ) {
        return current.get().resolveSlugFromCanonicalId( canonicalId );
    }

    @Override
    public Optional< String > resolveCanonicalIdFromSlug( final String slug ) {
        return current.get().resolveCanonicalIdFromSlug( slug );
    }

    @Override
    public IndexHealth health() { return health; }

    @Override
    public List< StructuralConflict > conflicts() { return conflicts; }

    @Override
    public Optional< Verification > verificationOf( final String canonicalId ) {
        return verifications.get( canonicalId );
    }

    @Override
    public StructuralProjectionSnapshot snapshot() {
        // revision first: a bump lands after its projection swap, so this never pairs a new revision with an old projection
        final long rev = revision.get();
        final StructuralProjection p = current.get();
        return new StructuralProjectionSnapshot() {
            @Override public long revision()       { return rev; }
            @Override public int pageCount()       { return p.pageCount(); }
            @Override public int clusterCount()    { return p.clusterCount(); }
            @Override public int tagCount()        { return p.tagCount(); }
            @Override public Instant generatedAt() { return p.generatedAt(); }
        };
    }

    /**
     * Promotion's structural step (the deferred {@code structural-index-persist} task, run with the write guard open):
     * writes the canonical-id and verification rows a standby indexed without writing. When the promotion's final
     * catch-up vouched for the projection ({@link #vouchProjection()}) and nothing has changed it since, the rows are
     * written from it, through the same per-page write a {@link #rebuild()} makes (same descriptors, the verification
     * recomputed now), followed by the same reload of the verification rows: the corpus is not re-parsed, unless page bodies are
     * recorded ({@code wikantik.attestation.enabled}), when every page is read once more to check its row. Otherwise
     * (no vouch, the projection moved after it, or writing is not allowed) this is a full {@link #rebuild()}.
     */
    public synchronized void persistOrRebuild() {
        if ( !deferredRows.takeVouch( revision.get(), persistAllowed ) ) {
            LOG.info( "Structural index: no vouched projection to persist; rebuilding in full" );
            rebuild();
            return;
        }
        final long startNanos = System.nanoTime();
        final int written = deferredRows.writeAll( current.get().allPages(), this::persistCanonicalId );
        verifications.reload();
        bodies.checkAll( pageManager );
        LOG.info( "Structural index persisted from the vouched projection: {} page(s) written, no re-parse, in {} ms",
                written, java.time.Duration.ofNanos( System.nanoTime() - startNanos ).toMillis() );
    }

    /**
     * Vouches that the projection now reflects the page store, for the next {@link #persistOrRebuild()}: the caller
     * (promotion's final catch-up) knows every page changed since the projection's last complete rebuild and has
     * applied each with {@link #refreshPage} or {@link #dropPage}. Refused while the last full rebuild did not
     * complete (or none ran), since the projection is then not known to cover the store.
     *
     * @return whether the vouch was recorded
     */
    public synchronized boolean vouchProjection() {
        return deferredRows.vouch( revision.get() );
    }

    /**
     * Re-indexes one page in place from its current text, exactly as a save of it does (rows written only when
     * persisting is allowed). Never throws.
     *
     * @return whether the page was found, read and indexed (false for a read that failed, so no vouch follows)
     */
    public synchronized boolean refreshPage( final String pageName ) {
        return indexPage( pageName, true );
    }

    /**
     * Drops a page that is gone from the store from the projection only, as a full rebuild would by not meeting it:
     * no row is retired here (the container that deleted the page did that), and another page carrying the same
     * canonical id keeps it. Writes nothing, so only an unexpected runtime failure throws.
     *
     * @return true: the projection no longer holds the page
     */
    public synchronized boolean dropPage( final String pageName ) {
        deferredRows.forget( pageName );
        current.get().resolveCanonicalIdFromSlug( pageName )
                .ifPresent( id -> applyIncrementalDelete( pageName, id, false ) );
        bodies.goneUnlessPresent( sharers, pageName );
        return true;
    }

    /** Called by {@link StructuralIndexEventListener} on save events. */
    synchronized void onPageSaved( final String pageName ) {
        indexPage( pageName, false );
    }

    /**
     * Re-index one page from its current text. Never throws.
     *
     * @param mustRead whether a page whose text could not be read is left as it is ({@code false} returned); else it
     *                 is indexed blank
     * @return {@code true} when the page was found and spliced into the projection
     */
    private boolean indexPage( final String pageName, final boolean mustRead ) {
        try {
            final Page page = pageManager.getPage( pageName );
            if ( page == null ) {
                LOG.warn( "indexPage({}): page not found — projection left unchanged", pageName );
                return false;
            }
            return PageTextReads.forIndex( pageManager, page, mustRead ).map( text -> {
                applyIncrementalUpdate( page, text );
                bodies.read( pageManager, page, text );
                return true;
            } ).orElse( false );
        } catch ( final Exception e ) {
            LOG.warn( "indexPage({}) failed: {}", pageName, e.getMessage() );
            return false;
        }
    }

    /**
     *  Maps a page's frontmatter to its structural descriptor.
     *
     *  <p>Shared by the full rebuild and the incremental update so the two can never disagree
     *  about how a page is read.</p>
     *
     *  @param canonicalId the page's canonical id, authored or synthesised
     *  @param page        the page being indexed
     *  @param fm          its parsed frontmatter
     *  @return the descriptor to place in the projection
     */
    private PageDescriptor toDescriptor( final String canonicalId, final Page page,
                                          final Map< String, Object > fm, final String body ) {
        // `cluster:` may be a scalar or a list. ClusterPath.memberships is the one
        // place that difference is resolved; the DAO column keeps the primary.
        final List< String > clusters = ClusterPath.memberships( fm.get( "cluster" ) );
        return new PageDescriptor(
                canonicalId,
                page.getName(),
                SpineFrontmatter.firstNonBlank( SpineFrontmatter.asString( fm.get( "title" ) ), page.getName() ),
                PageType.fromFrontmatter( fm.get( "type" ) ),
                clusters.isEmpty() ? null : clusters.get( 0 ),
                clusters,
                SpineFrontmatter.stringList( fm.get( "tags" ) ),
                SpineFrontmatter.asString( fm.get( "summary" ) ),
                page.getLastModified() == null ? null : page.getLastModified().toInstant(),
                fm.get( "derived_from" ) != null,
                com.wikantik.parser.markdown.ReaderTags.written( body ) );
    }

    /**
     *  Writes the canonical-id row and, unless that row was skipped, the page's verification
     *  stamp.
     *
     *  <p>Never throws: a DAO failure leaves the in-memory projection authoritative for this
     *  run. Verification is skipped only when we EXPLICITLY know the canonical_id was not
     *  written (stale-slug owner) — otherwise every boot logs a noisy FK violation against a
     *  row that does not exist.</p>
     *
     *  @param pd the descriptor just indexed
     *  @param fm its parsed frontmatter, read for the verification stamp
     */
    private void persistCanonicalId( final PageDescriptor pd, final Map< String, Object > fm ) {
        if ( !persistAllowed.getAsBoolean() ) {
            // A standby: no row is written (promotion's persist writes it), but the in-memory verification view
            // follows the page as it would after a write.
            deferredRows.defer( pd, fm );
            applyVerification( pd.canonicalId(), fm, false );
            return;
        }
        deferredRows.forget( pd.slug() );
        PageCanonicalIdsDao.UpsertResult upsertResult;
        try {
            upsertResult = dao.upsert( pd.canonicalId(), pd.slug(), pd.title(),
                                       pd.type().asFrontmatterValue(), pd.cluster() );
        } catch ( final RuntimeException dbx ) {
            LOG.warn( "DAO upsert failed for {} — in-memory projection will continue: {}",
                      pd.slug(), dbx.getMessage() );
            upsertResult = PageCanonicalIdsDao.UpsertResult.SKIPPED_STALE_SLUG_OWNER;
        }
        if ( upsertResult != PageCanonicalIdsDao.UpsertResult.SKIPPED_STALE_SLUG_OWNER ) {
            applyVerification( pd.canonicalId(), fm, true );
        }
    }

    /**
     * Re-read the saved page in isolation and splice its descriptor + relations into
     * a fresh projection — no full corpus re-scan. Authored canonical_ids are
     * persisted; synthesised ones live in memory only and surface in {@code conflicts}.
     */
    private void applyIncrementalUpdate( final Page page, final String text ) {
        final String slug = page.getName();
        final ParsedPage parsed = FrontmatterParser.parse( text );
        final Map< String, Object > fm = parsed.metadata();

        String canonicalId = SpineFrontmatter.asString( fm.get( "canonical_id" ) );
        final boolean authored = canonicalId != null && !canonicalId.isBlank();
        if ( !authored ) {
            canonicalId = UlidCreator.getUlid().toString();
        }

        final PageDescriptor next = toDescriptor( canonicalId, page, fm, parsed.body() );

        if ( authored ) {
            persistCanonicalId( next, fm );
        } else {
            deferredRows.forget( slug );
        }

        final StructuralProjection proj = current.get();

        final StructuralProjectionBuilder builder = new StructuralProjectionBuilder();
        for ( final PageDescriptor existing : proj.allPages() ) {
            if ( existing.slug().equals( slug ) ) continue;
            // Same id under another slug: a rename's stale old-slug entry (drop it), unless that page is still
            // live and carries the id itself (an authoring defect; rebuild() keeps both, so must we).
            if ( existing.canonicalId().equals( canonicalId )
                    && !( sharers.mayStillExist( existing.slug() )
                          && sharers.carriesCanonicalId( existing.slug(), canonicalId ) ) ) continue;
            builder.addPage( existing );
        }
        builder.addPage( next );
        current.set( builder.build() );
        revision.incrementAndGet();
        titles.onSaved( canonicalId, fm );

        final List< StructuralConflict > nextConflicts = withFreshTaxonomyConflicts( slug );
        if ( !authored ) {
            nextConflicts.add( new StructuralConflict(
                    slug, null, StructuralConflict.Kind.MISSING_CANONICAL_ID,
                    "page indexed under synthesised id " + canonicalId
                      + " — add canonical_id to frontmatter to make this stable" ) );
        }
        this.conflicts = List.copyOf( nextConflicts );
        this.unclaimed = (int) nextConflicts.stream()
                .filter( c -> c.kind() == StructuralConflict.Kind.MISSING_CANONICAL_ID ).count();
        this.health = new IndexHealth( IndexHealth.Status.UP,
                current.get().pageCount(), unclaimed,
                health.lastRebuildStartedAt(), health.lastRebuildFinishedAt(),
                health.lastRebuildDurationMillis(), health.lagSeconds() );
        metrics.update( snapshot(), health );
    }

    /**
     * The conflict list after a single-page change: the per-page conflicts (missing canonical_id) of every other
     * page, plus the taxonomy defects recomputed from the current projection. Taxonomy conflicts (duplicate,
     * headless, undeclared clusters, clusterless/multi-cluster hubs) depend on the whole corpus, so a save or
     * delete can create or clear them, so they are recomputed on every change rather than only by a full {@link #rebuild()}.
     */
    private List< StructuralConflict > withFreshTaxonomyConflicts( final String changedSlug ) {
        final List< StructuralConflict > next = new ArrayList<>();
        for ( final StructuralConflict c : conflicts ) {
            if ( c.kind() == StructuralConflict.Kind.MISSING_CANONICAL_ID && !changedSlug.equals( c.slug() ) ) {
                next.add( c );
            }
        }
        next.addAll( current.get().structuralConflicts() );
        return next;
    }

    /**
     * Registers a listener told when a deleted page's canonical_id is retired — the hook the
     * subsystems keyed on canonical_id (ownership, comments, citations) clean up through.
     * A {@code null} listener is ignored.
     */
    public void addPageRetirementListener( final PageRetirementListener listener ) {
        retirementListeners.add( listener );
    }

    /**
     * Called by {@link StructuralIndexEventListener} when a page is renamed. The renamer moves
     * the file without running save filters, so this is the only signal the index gets: re-index
     * the page under its new slug (its authored canonical_id moved with it, so the id row is
     * re-pointed rather than retired), then drop whatever still sits under the old slug — a page
     * without an authored id was re-indexed under a fresh synthesised one. Nothing is retired.
     * When the new slug fails to index the old entry is kept: dropping it would leave the page
     * invisible to the index until its next save.
     */
    synchronized void onPageRenamed( final String oldName, final String newName ) {
        if ( !indexPage( newName, false ) ) {
            LOG.warn( "onPageRenamed({} -> {}): new slug did not index — keeping the old entry", oldName, newName );
            return;
        }
        current.get().resolveCanonicalIdFromSlug( oldName )
                .ifPresent( staleId -> applyIncrementalDelete( oldName, staleId, false ) );
    }

    /**
     * A page was deleted. When its slug still maps to a canonical_id here, that id is retired —
     * a rename has already re-pointed it at the new slug, so the old slug no longer resolves —
     * and, after the index's own update, the retirement listeners run. They run under the index
     * lock, like the {@code page_canonical_ids} delete before them, so a save of the same page
     * cannot interleave with its cleanup; each is a handful of keyed DELETE/UPDATE statements.
     */
    synchronized void onPageDeleted( final String pageName ) {
        try {
            if ( sharers.mayStillExist( pageName ) ) {
                LOG.warn( "onPageDeleted({}): the page still exists (its delete failed?) — retiring nothing",
                          pageName );
                return;
            }
            bodies.goneUnlessPresent( sharers, pageName );
            final Optional< String > canonicalId = current.get().resolveCanonicalIdFromSlug( pageName );
            if ( canonicalId.isEmpty() ) {
                return;
            }
            final String id = canonicalId.get();
            final List< String > others = sharers.liveSharersOf( current.get(), id, pageName );
            if ( !others.isEmpty() ) {
                // Another live page carries the same canonical_id (an authoring defect). Its owners,
                // comments, citations and id row belong to it too: drop only this slug, then
                // re-index the sharer so the projection and the id row point at it.
                LOG.warn( "onPageDeleted({}): canonical_id {} is also carried by {} — not retiring it",
                          pageName, id, others );
                applyIncrementalDelete( pageName, id, false );
                others.forEach( other -> indexPage( other, false ) );
                return;
            }
            applyIncrementalDelete( pageName, id, true );
            retirementListeners.fire( pageName, id );
        } catch ( final Exception e ) {
            LOG.warn( "onPageDeleted({}) failed: {}", pageName, e.getMessage() );
        }
    }

    /**
     * Drop the descriptor for {@code slug}, with its title + conflict bookkeeping. With
     * {@code retireRow} the canonical_id's {@code page_canonical_ids} row (and through it the
     * verification + slug-history rows) goes too; without it — a rename's stale old-slug entry —
     * only the in-memory projection changes.
     */
    private void applyIncrementalDelete( final String slug, final String canonicalId, final boolean retireRow ) {
        if ( retireRow ) {
            try {
                dao.delete( canonicalId );
            } catch ( final RuntimeException dbx ) {
                LOG.warn( "dao.delete({}) failed: {}", canonicalId, dbx.getMessage() );
            }
            verifications.remove( canonicalId );
        }

        final StructuralProjection proj = current.get();
        final StructuralProjectionBuilder builder = new StructuralProjectionBuilder();
        for ( final PageDescriptor existing : proj.allPages() ) {
            // A retirement drops every descriptor of the id; a plain slug drop (rename's stale old slug, a deleted
            // sharer) must leave another slug that still carries the id indexed.
            if ( retireRow ? existing.canonicalId().equals( canonicalId ) : existing.slug().equals( slug ) ) continue;
            builder.addPage( existing );
        }
        current.set( builder.build() );
        revision.incrementAndGet();
        if ( current.get().slugsOf( canonicalId ).isEmpty() ) {
            titles.onDeleted( canonicalId );
        }

        this.conflicts = List.copyOf( withFreshTaxonomyConflicts( slug ) );
        this.unclaimed = (int) conflicts.stream()
                .filter( c -> c.kind() == StructuralConflict.Kind.MISSING_CANONICAL_ID ).count();
        this.health = new IndexHealth( IndexHealth.Status.UP,
                current.get().pageCount(), unclaimed,
                health.lastRebuildStartedAt(), health.lastRebuildFinishedAt(),
                health.lastRebuildDurationMillis(), health.lagSeconds() );
        metrics.update( snapshot(), health );
    }

    /**
     * Project frontmatter verification fields into {@code page_verification}, or with {@code persist} false (a
     * standby) into the in-memory view only. No-op when the verification DAO isn't wired (older constructors). The
     * confidence stored is the rule-engine's output — author overrides win,
     * but otherwise it's a function of verified_at + trusted-authors.
     */
    private void applyVerification( final String canonicalId, final Map< String, Object > fm, final boolean persist ) {
        if ( !verifications.wired() ) {
            return;
        }
        try {
            final Instant verifiedAt = SpineFrontmatter.parseInstant( fm.get( "verified_at" ) );
            final String verifiedBy  = SpineFrontmatter.asString( fm.get( "verified_by" ) );
            final var explicitOverride = com.wikantik.api.pagegraph.Confidence
                    .fromWire( fm.get( "confidence" ) );
            final com.wikantik.api.pagegraph.Audience audience =
                    com.wikantik.api.pagegraph.Audience.fromFrontmatter( fm.get( "audience" ) );
            final com.wikantik.api.pagegraph.Confidence confidence =
                    confidenceComputer.compute( verifiedAt, verifiedBy, explicitOverride, Instant.now() );
            final Verification verification = new Verification( verifiedAt, verifiedBy, confidence, audience );
            if ( persist ) {
                verifications.save( canonicalId, verification );
            } else {
                verifications.remember( canonicalId, verification );
            }
        } catch ( final RuntimeException ex ) {
            LOG.warn( "verification {} failed for {}: {}", persist ? "persistence" : "update", canonicalId, ex.getMessage() );
        }
    }

    @Override
    public Optional< PageTitleLookup > titleLookup() {
        return titles.lookup( current.get() );
    }
}
