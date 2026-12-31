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
package com.wikantik.attestation;

import com.google.gson.JsonArray;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.api.managers.PageManager;
import com.wikantik.page.subsystem.lifecycle.PageLifecycle;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Records attestations (DPA-14). The caller sends the hash of the text a person was shown; the record is written only
 * when that is the hash of the page's current body, and both happen under the page's save lock, which saves and
 * deletes of the page take too. A change made to a page file on disk takes no lock.
 */
public final class AttestationWrites {

    /** How often a write follows a page that is renamed while its lock is taken. */
    private static final int ATTEMPTS = 3;

    /** The product a release states (DPA-41). */
    public static final String RELEASE_PRODUCT = "wikantik";

    private final AttestationStore store;
    private final PageManager pages;
    private final PageLifecycle lifecycle;

    public AttestationWrites( final AttestationStore store, final PageManager pages, final PageLifecycle lifecycle ) {
        this.store = store;
        this.pages = pages;
        this.lifecycle = lifecycle;
    }

    /**
     * What a caller asks to record, its fields already checked for shape and length.
     *
     * @param bodyHash  null for {@code withdrawn}
     * @param withdraws set for {@code withdrawn} only
     */
    public record Request( AttestationKind kind, String canonicalId, String bodyHash, Long withdraws, String byName,
                           String byRef, String note, Instant actedAt, String sourceProduct, String sourceItem,
                           String sourceUrl, String idempotencyKey ) {

        /** Tells a repeat of this request from another one under the same idempotency key. */
        private String contentHash() {
            final JsonArray fields = new JsonArray();
            for ( final Object field : new Object[] { kind.wire(), canonicalId, bodyHash, withdraws, byName, byRef, note,
                    actedAt, sourceProduct, sourceItem, sourceUrl } ) {
                fields.add( field == null ? null : field.toString() );
            }
            try {
                return HexFormat.of().formatHex( MessageDigest.getInstance( "SHA-256" )
                        .digest( fields.toString().getBytes( StandardCharsets.UTF_8 ) ) );
            } catch ( final NoSuchAlgorithmException e ) {
                throw new IllegalStateException( "SHA-256 is missing", e );
            }
        }
    }

    /** What became of a request. Only {@link Recorded} wrote anything. */
    public sealed interface Outcome {
    }

    /** A new record, with the page's state after it. */
    public record Recorded( PageAttestation attestation, ApprovalState state ) implements Outcome {
    }

    /** The first record of this idempotency key, with the page's state now. */
    public record Repeated( PageAttestation attestation, ApprovalState state ) implements Outcome {
    }

    /** The idempotency key was used before with different content. */
    public record Conflict( long earlierId ) implements Outcome {
    }

    /** No page has this id. */
    public record PageMissing() implements Outcome {
    }

    /**
     * The body is not the one the caller hashed.
     *
     * @param approvedVersion the version of the page's approval when its text is still in the history, else null
     */
    public record Changed( String slug, Integer currentVersion, String currentHash, Integer approvedVersion )
            implements Outcome {
    }

    /** {@code built} without an approval that is not withdrawn. */
    public record NotApproved() implements Outcome {
    }

    /** A withdrawal of a record another owner's key wrote. */
    public record NotYours() implements Outcome {
    }

    /** {@code withdraws} names no record of this page that can be withdrawn. */
    public record NothingToWithdraw() implements Outcome {
    }

    /**
     * @param keyOwner owner of the calling key: who may withdraw the record, under this key or a later one
     * @throws IllegalStateException when the page or the records cannot be read or written
     */
    public Outcome record( final Request request, final String keyOwner ) {
        final String contentHash = request.contentHash();
        // Before the page is looked at: it may have changed since the first write.
        final Optional< Outcome > repeat = repeatOf( request, contentHash, keyOwner );
        if ( repeat.isPresent() ) {
            return repeat.get();
        }
        for ( int attempt = 0; attempt < ATTEMPTS; attempt++ ) {
            final Optional< String > slug = slugOf( request.canonicalId() );
            if ( slug.isEmpty() ) {
                return new PageMissing();
            }
            try {
                final Optional< Outcome > outcome = PageLifecycle.underPageLock( lifecycle, slug.get(),
                        () -> underLock( slug.get(), request, contentHash, keyOwner ) );
                if ( outcome.isPresent() ) {
                    return outcome.get();
                }
            } catch ( final WikiException e ) {
                throw new IllegalStateException( "the attestation of page " + slug.get() + " failed", e );
            }
        }
        throw new IllegalStateException( "page " + request.canonicalId() + " kept being renamed" );
    }

    /** The answer to a key that was used before: the first record again, or a conflict; empty for a new key. */
    private Optional< Outcome > repeatOf( final Request request, final String contentHash, final String keyOwner ) {
        return store.attestations().findByIdempotencyKey( keyOwner, request.idempotencyKey() )
                .map( earlier -> earlier.content().requestHash().equals( contentHash )
                        ? new Repeated( earlier, stateOf( earlier.content().canonicalId().strip() ) )
                        : new Conflict( earlier.id() ) );
    }

    /**
     * The page's state now, from its records and its current body; for a page that is gone, the last body it had.
     */
    public ApprovalState stateOf( final String canonicalId ) {
        return new PinReads( store, pages ).describe( canonicalId ).map( page -> page.approval().state() )
                .orElseGet( () -> PageApproval.from( store.attestations().listForPage( canonicalId ),
                        store.bodies().find( canonicalId ).map( PageBodyState::bodyHash ).orElse( null ) ).state() );
    }

    /**
     * Takes back every {@code approved} and {@code built} record of a page that is not withdrawn yet (DPA-41), in one
     * transaction under the page's lock. Nothing is removed. A page that is gone is released too.
     *
     * @param byName   the name of the administrator, as the records state it
     * @param keyOwner the administrator's login
     * @return the {@code withdrawn} records written; empty when there was nothing to take back
     * @throws IllegalStateException when the records cannot be read or written
     */
    public List< PageAttestation > release( final String canonicalId, final String byName, final String keyOwner,
                                            final String note ) {
        return underRecordedName( canonicalId, slug -> withdrawAll( slug, canonicalId, byName, keyOwner, note ) )
                .orElseGet( List::of );
    }

    /**
     * Runs {@code body} under the lock of the name the page is recorded under, deleted pages included; empty when
     * there is nothing recorded for the id.
     */
    < T > Optional< T > underRecordedName( final String canonicalId, final Function< String, T > body ) {
        for ( int attempt = 0; attempt < ATTEMPTS; attempt++ ) {
            final Optional< String > slug = recordedName( canonicalId );
            if ( slug.isEmpty() ) {
                return Optional.empty();
            }
            try {
                final Optional< T > done = PageLifecycle.underPageLock( lifecycle, slug.get(),
                        () -> recordedName( canonicalId ).equals( slug )
                                ? Optional.of( body.apply( slug.get() ) ) : Optional.< T >empty() );
                if ( done.isPresent() ) {
                    return done;
                }
            } catch ( final WikiException e ) {
                throw new IllegalStateException( "the attestations of page " + slug.get() + " failed", e );
            }
        }
        throw new IllegalStateException( "page " + canonicalId + " kept being renamed" );
    }

    /** The name in the page's row, or else in its newest record. */
    private Optional< String > recordedName( final String canonicalId ) {
        return store.bodies().find( canonicalId ).map( PageBodyState::slug )
                .or( () -> store.attestations().listForPage( canonicalId, 1 ).stream().findFirst()
                        .map( newest -> newest.content().slug() ) );
    }

    private List< PageAttestation > withdrawAll( final String slug, final String canonicalId, final String byName,
                                                 final String keyOwner, final String note ) {
        final List< PageAttestation > records = store.attestations().listForPage( canonicalId );
        final Set< Long > withdrawn = records.stream().map( r -> r.content().withdraws() ).filter( Objects::nonNull )
                .collect( Collectors.toSet() );
        final Instant now = Instant.now();
        final List< NewAttestation > withdrawals = records.stream()
                .filter( r -> r.content().kind() == AttestationKind.APPROVED
                        || r.content().kind() == AttestationKind.BUILT )
                .filter( r -> !withdrawn.contains( r.id() ) )
                .map( target -> {
                    final Request request = new Request( AttestationKind.WITHDRAWN, canonicalId, null, target.id(),
                            byName, null, note, now, RELEASE_PRODUCT, null, null, "release-" + UUID.randomUUID() );
                    return new NewAttestation( request.kind(), target.content().canonicalId(), slug, null, null,
                            target.id(), byName, null, note, now, RELEASE_PRODUCT, null, null, keyOwner,
                            request.idempotencyKey(), request.contentHash() );
                } ).toList();
        return store.attestations().recordAll( withdrawals );
    }

    private Optional< String > slugOf( final String canonicalId ) {
        return store.bodies().find( canonicalId ).filter( row -> !row.deleted() ).map( PageBodyState::slug );
    }

    /** Empty when the page is no longer named {@code slug}, so the lock held is not its lock. */
    private Optional< Outcome > underLock( final String slug, final Request request, final String contentHash,
                                           final String keyOwner ) {
        final Optional< PinReads.Description > read = new PinReads( store, pages ).describe( request.canonicalId() );
        if ( read.isEmpty() ) {
            return Optional.of( new PageMissing() );
        }
        final PinReads.Description page = read.get();
        if ( !page.slug().equals( slug ) ) {
            return Optional.empty();
        }
        // Again, now that nothing can change: the first call with this key may have been written while this one
        // waited for the lock, and a save in between must not turn its repeat into "changed".
        final Optional< Outcome > repeat = repeatOf( request, contentHash, keyOwner );
        if ( repeat.isPresent() ) {
            return repeat;
        }
        final Outcome refusal = request.kind() == AttestationKind.WITHDRAWN
                ? withdrawalRefusal( request, keyOwner ) : textRefusal( request, page );
        if ( refusal != null ) {
            return Optional.of( refusal );
        }
        final boolean withdrawal = request.kind() == AttestationKind.WITHDRAWN;
        final RecordOutcome written = store.attestations().record( new NewAttestation( request.kind(),
                request.canonicalId(), slug, withdrawal ? null : page.version(),
                withdrawal ? null : page.bodyHash(), request.withdraws(), request.byName(), request.byRef(),
                request.note(), request.actedAt(), request.sourceProduct(), request.sourceItem(), request.sourceUrl(),
                keyOwner, request.idempotencyKey(), contentHash ) );
        return Optional.of( switch ( written ) {
            case RecordOutcome.Recorded r -> new Recorded( r.attestation(), PageApproval.from(
                    store.attestations().listForPage( request.canonicalId() ), page.bodyHash() ).state() );
            // Two calls with one key at the same time, for two pages: the other one won.
            case RecordOutcome.Repeated r -> new Repeated( r.attestation(), page.approval().state() );
            case RecordOutcome.Conflict c -> new Conflict( c.earlierId() );
            case RecordOutcome.AlreadyWithdrawn w -> new NothingToWithdraw();
        } );
    }

    private static Outcome textRefusal( final Request request, final PinReads.Description page ) {
        final PageAttestation approved = page.approval().approved();
        if ( !page.bodyHash().equals( request.bodyHash() ) ) {
            return new Changed( page.slug(), page.version(), page.bodyHash(),
                    page.approvedTextAvailable() ? approved.content().version() : null );
        }
        return request.kind() == AttestationKind.BUILT && approved == null ? new NotApproved() : null;
    }

    private Outcome withdrawalRefusal( final Request request, final String keyOwner ) {
        final Optional< PageAttestation > target = store.attestations().findById( request.withdraws() )
                .filter( a -> a.content().canonicalId().strip().equals( request.canonicalId() ) )
                .filter( a -> a.content().kind() != AttestationKind.WITHDRAWN );
        if ( target.isEmpty() ) {
            return new NothingToWithdraw();
        }
        return Objects.equals( target.get().content().keyOwner(), keyOwner ) ? null : new NotYours();
    }
}
