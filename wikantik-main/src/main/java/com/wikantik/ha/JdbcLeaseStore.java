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
package com.wikantik.ha;

import com.wikantik.jdbc.Jdbc;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.Optional;

/**
 * Postgres-backed {@link LeaseStore}. Uses {@link Jdbc#unguarded} so the lease itself is never refused by the
 * write guard it feeds, and starts every write with {@code SET TRANSACTION READ WRITE} so a read-only session
 * default cannot block it.
 */
public final class JdbcLeaseStore implements LeaseStore {

    private static final String READ = """
            SELECT holder, epoch, expires, renewed, released, holder_version, last_takeover, takeover_kind, hold,
                   expires < now() AS expired, now() AS db_now, renewed < pg_postmaster_start_time() AS stack_restarted
              FROM ha_lease WHERE name = 'active'""";

    /**
     * Takes a free row in one statement. {@code restarted} ({@code renewed < pg_postmaster_start_time()}: Postgres
     * restarted since the holder last renewed, which on a single host is a whole-stack restart) turns off the
     * suppression and the window stamp of an unplanned takeover, decided here under {@code FOR UPDATE} so it cannot go
     * stale; the hold ({@code NOT hold}) still blocks it, and every other column, {@code takeover_kind} included, is
     * written as for any unplanned takeover. Every acquire sets {@code renewed = now()}, so a new holder's row never
     * reads as restarted. Binds: 1 the hold window in seconds, 2 the epoch seen, 3 the holder, 4 the lease in seconds,
     * 5 the version.
     */
    private static final String ACQUIRE = """
            WITH cur AS (
              SELECT (NOT released AND epoch > 0) AS unplanned,
                     (renewed < pg_postmaster_start_time()) AS restarted,
                     (NOT released AND epoch > 0 AND renewed >= pg_postmaster_start_time()
                          AND last_unplanned_takeover IS NOT NULL
                          AND last_unplanned_takeover > now() - make_interval(secs => ?)) AS suppress
                FROM ha_lease
               WHERE name = 'active' AND epoch = ? AND NOT hold
                 AND (released OR epoch = 0 OR expires < now())
                 FOR UPDATE)
            UPDATE ha_lease l SET
              hold                    = cur.suppress,
              holder                  = CASE WHEN cur.suppress THEN l.holder ELSE ? END,
              epoch                   = CASE WHEN cur.suppress THEN l.epoch ELSE l.epoch + 1 END,
              expires                 = CASE WHEN cur.suppress THEN l.expires ELSE now() + make_interval(secs => ?) END,
              renewed                 = CASE WHEN cur.suppress THEN l.renewed ELSE now() END,
              released                = CASE WHEN cur.suppress THEN l.released ELSE false END,
              holder_version          = CASE WHEN cur.suppress THEN l.holder_version ELSE ? END,
              last_takeover           = CASE WHEN cur.suppress THEN l.last_takeover ELSE now() END,
              takeover_kind           = CASE WHEN cur.suppress THEN l.takeover_kind
                                             WHEN cur.unplanned THEN 'unplanned' ELSE 'planned' END,
              last_unplanned_takeover = CASE WHEN NOT cur.suppress AND cur.unplanned AND NOT cur.restarted THEN now()
                                             ELSE l.last_unplanned_takeover END
              FROM cur WHERE l.name = 'active'
            RETURNING l.epoch, l.hold, l.takeover_kind""";

    private static final String RENEW = """
            UPDATE ha_lease SET expires = now() + make_interval(secs => ?), renewed = now()
             WHERE name = 'active' AND holder = ? AND epoch = ?""";

    private static final String RELEASE = """
            UPDATE ha_lease SET holder = NULL, released = true, expires = now()
             WHERE name = 'active' AND holder = ? AND epoch = ?""";

    /** {@link #RELEASE}, also putting back the {@code holder_version} read before the acquire. */
    private static final String HAND_BACK = """
            UPDATE ha_lease SET holder = NULL, released = true, expires = now(), holder_version = ?
             WHERE name = 'active' AND holder = ? AND epoch = ?""";

    /**
     * Sets or clears the hold. Clearing a hold that was set also resets the hold window; clearing when none was set
     * (an idempotent {@code DELETE /admin/ha/hold}) leaves the window alone. {@code hold} on the right is the old value.
     * Binds: 1 the new hold, 2 the new hold.
     */
    private static final String SET_HOLD = "UPDATE ha_lease SET hold = ?, "
            + "last_unplanned_takeover = CASE WHEN ? OR NOT hold THEN last_unplanned_takeover ELSE NULL END "
            + "WHERE name = 'active'";

    private final Jdbc jdbc;

    public JdbcLeaseStore( final DataSource ds ) {
        this.jdbc = Jdbc.unguarded( ds );
    }

    @Override
    public LeaseRow read() throws SQLException {
        return jdbc.queryOne( READ, ps -> { }, JdbcLeaseStore::mapRow )
                .orElseThrow( () -> new SQLException( "ha_lease has no 'active' row; apply migration V101" ) );
    }

    @Override
    public AcquireResult acquire( final String holder, final long seenEpoch, final String version,
                                  final Duration lease, final Duration holdWindow ) throws SQLException {
        return write( conn -> {
            final Optional< AcquireResult > r = jdbc.queryOne( conn, ACQUIRE, ps -> {
                ps.setLong( 1, holdWindow.toSeconds() );
                ps.setLong( 2, seenEpoch );
                ps.setString( 3, holder );
                ps.setLong( 4, lease.toSeconds() );
                ps.setString( 5, version );
            }, rs -> {
                final long epoch = rs.getLong( 1 );
                if ( rs.getBoolean( 2 ) ) return new AcquireResult.Suppressed( epoch );
                return new AcquireResult.Acquired( epoch, TakeoverKind.fromColumn( rs.getString( 3 ) ) );
            } );
            return r.orElseGet( AcquireResult.Lost::new );
        } );
    }

    @Override
    public boolean renew( final String holder, final long epoch, final Duration lease ) throws SQLException {
        return write( conn -> jdbc.update( conn, RENEW, ps -> {
            ps.setLong( 1, lease.toSeconds() );
            ps.setString( 2, holder );
            ps.setLong( 3, epoch );
        } ) == 1 );
    }

    @Override
    public boolean release( final String holder, final long epoch ) throws SQLException {
        return write( conn -> jdbc.update( conn, RELEASE, ps -> {
            ps.setString( 1, holder );
            ps.setLong( 2, epoch );
        } ) == 1 );
    }

    @Override
    public boolean handBack( final String holder, final long epoch, final String previousVersion ) throws SQLException {
        return write( conn -> jdbc.update( conn, HAND_BACK, ps -> {
            ps.setString( 1, previousVersion );
            ps.setString( 2, holder );
            ps.setLong( 3, epoch );
        } ) == 1 );
    }

    @Override
    public void setHold( final boolean hold ) throws SQLException {
        write( conn -> jdbc.update( conn, SET_HOLD, ps -> {
            ps.setBoolean( 1, hold );
            ps.setBoolean( 2, hold );
        } ) );
    }

    private < T > T write( final com.wikantik.jdbc.TransactionBody< T > body ) throws SQLException {
        return jdbc.inTransaction( conn -> {
            jdbc.execute( conn, "SET TRANSACTION READ WRITE" );
            return body.run( conn );
        } );
    }

    private static LeaseRow mapRow( final ResultSet rs ) throws SQLException {
        return new LeaseRow( rs.getString( "holder" ), rs.getLong( "epoch" ),
                instant( rs, "expires" ), instant( rs, "renewed" ), rs.getBoolean( "released" ),
                rs.getString( "holder_version" ), instant( rs, "last_takeover" ),
                TakeoverKind.fromColumn( rs.getString( "takeover_kind" ) ), rs.getBoolean( "hold" ),
                rs.getBoolean( "expired" ), instant( rs, "db_now" ), rs.getBoolean( "stack_restarted" ) );
    }

    private static java.time.Instant instant( final ResultSet rs, final String col ) throws SQLException {
        final Timestamp t = rs.getTimestamp( col );
        return t == null ? null : t.toInstant();
    }
}
