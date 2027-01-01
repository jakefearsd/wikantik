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

import com.wikantik.jdbc.Jdbc;
import com.wikantik.jdbc.SqlBinder;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * JDBC store for {@code page_attestations} (V110). A record is inserted and, by an administrator, deleted with
 * every other record of its page; it is never changed, and the application's role holds no UPDATE on the table.
 * The records hold no page text (DPA-23). Who may write, withdraw or delete is the caller's decision.
 */
public final class PageAttestationRepository {

    private static final Logger LOG = LogManager.getLogger( PageAttestationRepository.class );

    private static final String SELECT = "SELECT id, kind, canonical_id, slug, version, body_hash, withdraws, "
            + "by_name, by_ref, note, acted_at, recorded_at, source_product, source_item, source_url, key_owner, "
            + "idempotency_key, request_hash FROM page_attestations ";

    private final Jdbc jdbc;

    public PageAttestationRepository( final DataSource dataSource ) {
        this.jdbc = new Jdbc( dataSource );
    }

    /**
     * Writes a record and, in the same transaction, moves its page to the end of the change list (DPA-13).
     * A repeated idempotency key or a second withdrawal writes nothing; see {@link RecordOutcome}.
     *
     * @throws IllegalArgumentException for an unknown kind, or when {@code withdraws} names no record of the
     *     same page
     * @throws IllegalStateException    when the database refuses or fails the write
     */
    public RecordOutcome record( final NewAttestation a ) {
        requireKnownKind( a );
        try {
            return jdbc.inTransaction( conn -> recordIn( conn, a ) );
        } catch ( final SQLException e ) {
            throw failed( "record for " + a.canonicalId(), e );
        }
    }

    /**
     * As {@link #record}, for several records in one transaction: all are written or none. One that writes nothing
     * (a repeated key, a record already withdrawn) is left out of the answer.
     *
     * @return the records written, in the order given
     */
    public List< PageAttestation > recordAll( final List< NewAttestation > all ) {
        all.forEach( PageAttestationRepository::requireKnownKind );
        try {
            return jdbc.inTransaction( conn -> {
                final List< PageAttestation > written = new ArrayList<>( all.size() );
                for ( final NewAttestation a : all ) {
                    if ( recordIn( conn, a ) instanceof RecordOutcome.Recorded recorded ) {
                        written.add( recorded.attestation() );
                    }
                }
                return written;
            } );
        } catch ( final SQLException e ) {
            throw failed( "record of " + all.size() + " attestations", e );
        }
    }

    private static void requireKnownKind( final NewAttestation a ) {
        if ( a.kind() == AttestationKind.UNKNOWN ) {
            throw new IllegalArgumentException( "an unknown kind cannot be recorded" );
        }
    }

    /** One record and its page's new place in the change list, within the caller's transaction. */
    private RecordOutcome recordIn( final Connection conn, final NewAttestation a ) throws SQLException {
        if ( a.withdraws() != null ) {
            requireTargetOnSamePage( conn, a );
        }
        final Optional< Long > id = insert( conn, a );
        if ( id.isEmpty() ) {
            return existing( conn, a );
        }
        PageBodyStateRepository.markChanged( jdbc, conn, a.canonicalId(), a.slug(), a.version(), a.bodyHash() );
        return new RecordOutcome.Recorded( one( conn, "WHERE id = ?", ps -> ps.setLong( 1, id.get() ) )
                .orElseThrow( () -> new SQLException( "inserted attestation " + id.get() + " is gone" ) ) );
    }

    /** The record with this id: among others, the one a {@code withdrawn} record points at. */
    public Optional< PageAttestation > findById( final long id ) {
        return find( "read of " + id, "WHERE id = ?", ps -> ps.setLong( 1, id ) );
    }

    /**
     * The record this owner wrote with this key. A repeat of a write is answered from here before the page's
     * current hash is compared, because the page may have changed since the first write.
     */
    public Optional< PageAttestation > findByIdempotencyKey( final String keyOwner, final String idempotencyKey ) {
        return find( "read by idempotency key", "WHERE key_owner = ? AND idempotency_key = ?", ps -> {
            ps.setString( 1, keyOwner );
            ps.setString( 2, idempotencyKey );
        } );
    }

    /** The {@code withdrawn} record that takes back {@code id}, if any. */
    public Optional< PageAttestation > findWithdrawalOf( final long id ) {
        return find( "read of the withdrawal of " + id, "WHERE withdraws = ?", ps -> ps.setLong( 1, id ) );
    }

    /** All of a page's records, newest first: what its state is worked out from (DPA-20). */
    public List< PageAttestation > listForPage( final String canonicalId ) {
        return list( "list for " + canonicalId, "WHERE canonical_id = ? ORDER BY id DESC",
                ps -> ps.setString( 1, canonicalId ) );
    }

    /** All records of the given pages, newest first: what their states are worked out from, in one read. */
    public List< PageAttestation > listForPages( final Collection< String > canonicalIds ) {
        if ( canonicalIds.isEmpty() ) {
            return List.of();
        }
        return list( "list for " + canonicalIds.size() + " pages", "WHERE canonical_id = ANY (?) ORDER BY id DESC",
                ps -> ps.setArray( 1, ps.getConnection().createArrayOf( "bpchar", canonicalIds.toArray() ) ) );
    }

    /**
     * The records that protect the page now named {@code slug}, newest first: those that count by
     * {@link PageApproval#counting}, so a {@code built} record whose approval was taken back protects nothing. The
     * page is the one with {@code canonicalId} (may be {@code null}) and any id the wiki still binds to the name, so
     * a text that lost its id keeps its records.
     */
    public List< PageAttestation > listLiveForPage( final String canonicalId, final String slug ) {
        final List< PageAttestation > all = list( "list of live records for " + slug, "WHERE canonical_id = ? "
                + "OR canonical_id IN (SELECT canonical_id FROM page_canonical_ids WHERE current_slug = ? UNION "
                + "SELECT canonical_id FROM page_body_state WHERE slug = ? AND NOT deleted) ORDER BY id DESC", ps -> {
            ps.setString( 1, canonicalId );
            ps.setString( 2, slug );
            ps.setString( 3, slug );
        } );
        // Which records count is decided page by page: an id's approvals say nothing about another id's records.
        return all.stream().collect( Collectors.groupingBy( a -> a.content().canonicalId().strip() ) ).values().stream()
                .flatMap( ofOnePage -> PageApproval.counting( ofOnePage ).stream() )
                .sorted( Comparator.comparingLong( PageAttestation::id ).reversed() ).toList();
    }

    /**
     * A page's newest {@code limit} records, newest first. A withdrawal is newer than its target, so the
     * withdrawal of any record listed here is listed too.
     */
    public List< PageAttestation > listForPage( final String canonicalId, final int limit ) {
        return list( "list for " + canonicalId, "WHERE canonical_id = ? ORDER BY id DESC LIMIT ?", ps -> {
            ps.setString( 1, canonicalId );
            ps.setInt( 2, limit );
        } );
    }

    /** Records of every page, those that are gone included, newest first, one window at a time (DPA-40). */
    public List< PageAttestation > listAll( final AttestationFilter filter, final int limit, final long offset ) {
        final String kind = filter.kind() == null ? null : filter.kind().wire();
        return list( "list of all", "WHERE (?::text IS NULL OR canonical_id = ? OR slug = ? OR canonical_id IN ("
                + "SELECT canonical_id FROM page_body_state WHERE slug = ?)) AND (?::text IS NULL OR kind = ?) "
                + "AND (?::text IS NULL OR source_product = ?) ORDER BY id DESC LIMIT ? OFFSET ?", ps -> {
            for ( int i = 1; i <= 4; i++ ) {
                ps.setString( i, filter.page() );
            }
            ps.setString( 5, kind );
            ps.setString( 6, kind );
            ps.setString( 7, filter.sourceProduct() );
            ps.setString( 8, filter.sourceProduct() );
            ps.setInt( 9, limit );
            ps.setLong( 10, offset );
        } );
    }

    /**
     * Every name the page with this id has, or had: where its body row and the structural index place it now, and
     * the name on each of its records. Current places come first. A page that still stands under one of them is
     * the page, whatever a "deleted" flag says.
     */
    public List< String > namesOf( final String canonicalId ) {
        try {
            return jdbc.query( "SELECT name FROM ("
                    + "SELECT slug AS name, 0 AS rank FROM page_body_state WHERE canonical_id = ? UNION ALL "
                    + "SELECT current_slug, 1 FROM page_canonical_ids WHERE canonical_id = ? UNION ALL "
                    + "SELECT slug, 2 FROM page_attestations WHERE canonical_id = ?) names "
                    + "GROUP BY name ORDER BY MIN(rank), name", ps -> {
                ps.setString( 1, canonicalId );
                ps.setString( 2, canonicalId );
                ps.setString( 3, canonicalId );
            }, rs -> rs.getString( 1 ) );
        } catch ( final SQLException e ) {
            throw failed( "names of " + canonicalId, e );
        }
    }

    /**
     * Deletes every record of a page and returns how many there were. The caller allows this only for a page
     * that no longer exists (DPA-42).
     */
    public int deleteAll( final String canonicalId ) {
        try {
            return jdbc.update( "DELETE FROM page_attestations WHERE canonical_id = ?",
                    ps -> ps.setString( 1, canonicalId ) );
        } catch ( final SQLException e ) {
            throw failed( "delete for " + canonicalId, e );
        }
    }

    private void requireTargetOnSamePage( final Connection conn, final NewAttestation a ) throws SQLException {
        final Optional< PageAttestation > target = one( conn, "WHERE id = ?", ps -> ps.setLong( 1, a.withdraws() ) );
        if ( target.isEmpty() || !target.get().content().canonicalId().equals( a.canonicalId() ) ) {
            throw new IllegalArgumentException(
                    "page " + a.canonicalId() + " has no attestation " + a.withdraws() + " to withdraw" );
        }
    }

    /** The new id, or empty when a unique index already holds this key or this withdrawal. */
    private Optional< Long > insert( final Connection conn, final NewAttestation a ) throws SQLException {
        return jdbc.insertReturningKey( conn, "INSERT INTO page_attestations (kind, canonical_id, slug, version, "
                + "body_hash, withdraws, by_name, by_ref, note, acted_at, source_product, source_item, source_url, "
                + "key_owner, idempotency_key, request_hash) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                + "ON CONFLICT DO NOTHING", ps -> {
            ps.setString( 1, a.kind().wire() );
            ps.setString( 2, a.canonicalId() );
            ps.setString( 3, a.slug() );
            ps.setObject( 4, a.version(), Types.INTEGER );
            ps.setString( 5, a.bodyHash() );
            ps.setObject( 6, a.withdraws(), Types.BIGINT );
            ps.setString( 7, a.byName() );
            ps.setString( 8, a.byRef() );
            ps.setString( 9, a.note() );
            ps.setTimestamp( 10, Timestamp.from( a.actedAt() ) );
            ps.setString( 11, a.sourceProduct() );
            ps.setString( 12, a.sourceItem() );
            ps.setString( 13, a.sourceUrl() );
            ps.setString( 14, a.keyOwner() );
            ps.setString( 15, a.idempotencyKey() );
            ps.setString( 16, a.requestHash() );
        }, rs -> rs.getLong( "id" ) );
    }

    /** Why the insert wrote nothing. */
    private RecordOutcome existing( final Connection conn, final NewAttestation a ) throws SQLException {
        final Optional< PageAttestation > sameKey = one( conn, "WHERE key_owner = ? AND idempotency_key = ?", ps -> {
            ps.setString( 1, a.keyOwner() );
            ps.setString( 2, a.idempotencyKey() );
        } );
        if ( sameKey.isPresent() ) {
            return sameKey.get().content().requestHash().equals( a.requestHash() )
                    ? new RecordOutcome.Repeated( sameKey.get() )
                    : new RecordOutcome.Conflict( sameKey.get().id() );
        }
        return one( conn, "WHERE withdraws = ?", ps -> ps.setObject( 1, a.withdraws(), Types.BIGINT ) )
                .< RecordOutcome >map( w -> new RecordOutcome.AlreadyWithdrawn( w.id() ) )
                .orElseThrow( () -> new SQLException( "attestation insert wrote nothing and nothing conflicts" ) );
    }

    private Optional< PageAttestation > one( final Connection conn, final String where, final SqlBinder binder )
            throws SQLException {
        return jdbc.queryOne( conn, SELECT + where, binder, PageAttestationRepository::toAttestation );
    }

    private Optional< PageAttestation > find( final String description, final String where, final SqlBinder binder ) {
        try {
            return jdbc.queryOne( SELECT + where, binder, PageAttestationRepository::toAttestation );
        } catch ( final SQLException e ) {
            throw failed( description, e );
        }
    }

    private List< PageAttestation > list( final String description, final String where, final SqlBinder binder ) {
        try {
            return jdbc.query( SELECT + where, binder, PageAttestationRepository::toAttestation );
        } catch ( final SQLException e ) {
            throw failed( description, e );
        }
    }

    private static IllegalStateException failed( final String description, final SQLException e ) {
        LOG.warn( "page_attestations {} failed: {}", description, e.getMessage(), e );
        return new IllegalStateException( "page_attestations " + description + " failed", e );
    }

    private static PageAttestation toAttestation( final ResultSet rs ) throws SQLException {
        return new PageAttestation( rs.getLong( "id" ), rs.getTimestamp( "recorded_at" ).toInstant(),
                new NewAttestation( AttestationKind.fromWire( rs.getString( "kind" ) ),
                        rs.getString( "canonical_id" ), rs.getString( "slug" ),
                        rs.getObject( "version", Integer.class ), rs.getString( "body_hash" ),
                        rs.getObject( "withdraws", Long.class ), rs.getString( "by_name" ), rs.getString( "by_ref" ),
                        rs.getString( "note" ), rs.getTimestamp( "acted_at" ).toInstant(),
                        rs.getString( "source_product" ), rs.getString( "source_item" ),
                        rs.getString( "source_url" ), rs.getString( "key_owner" ),
                        rs.getString( "idempotency_key" ), rs.getString( "request_hash" ) ) );
    }
}
