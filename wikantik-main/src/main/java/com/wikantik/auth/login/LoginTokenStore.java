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
package com.wikantik.auth.login;

import com.wikantik.jdbc.JdbcSupport;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;

/**
 * Remember-me records in the {@code login_token} table, shared by every app container on one
 * database. Only the SHA-256 of a token is stored, never the token itself.
 */
public final class LoginTokenStore extends JdbcSupport {

    private static final Logger LOG = LogManager.getLogger( LoginTokenStore.class );

    /** How the login that produced a record was authenticated. */
    public enum Origin {
        PASSWORD, SSO;

        String column() {
            return name().toLowerCase( Locale.ROOT );
        }
    }

    private static final Duration SCRUB_PERIOD = Duration.ofHours( 1 );
    private final java.util.concurrent.atomic.AtomicReference< Instant > lastScrub = new java.util.concurrent.atomic.AtomicReference<>();

    public LoginTokenStore( final DataSource ds ) {
        super( ds );
    }

    @Override
    protected Logger log() { return LOG; }

    /** Stores a record; fails on a duplicate token. */
    public void issue( final String token, final String loginName, final Origin origin, final Instant expires )
            throws SQLException {
        update( "INSERT INTO login_token (token_hash, login_name, origin, expires) VALUES (?, ?, ?, ?)",
                ps -> bindRecord( ps, token, loginName, origin, expires ) );
    }

    /** Stores the record of a single sign-on login; fails on a duplicate token. */
    public void issue( final String token, final String loginName, final SsoLogin login, final Instant expires )
            throws SQLException {
        update( "INSERT INTO login_token (token_hash, login_name, origin, expires, sso_issuer, sso_session, sso_subject, "
                + "sso_id_token) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", ps -> {
            bindRecord( ps, token, loginName, Origin.SSO, expires );
            ps.setString( 5, login.from().issuer() );
            ps.setString( 6, login.from().sid() );
            ps.setString( 7, login.from().subject() );
            ps.setString( 8, login.idToken() );
        } );
    }

    /** Stores a record unless one exists for the token; true when a row was inserted. */
    public boolean insertIfAbsent( final String token, final String loginName, final Origin origin,
                                   final Instant expires ) throws SQLException {
        return update( "INSERT INTO login_token (token_hash, login_name, origin, expires) VALUES (?, ?, ?, ?) "
                + "ON CONFLICT DO NOTHING", ps -> bindRecord( ps, token, loginName, origin, expires ) ) > 0;
    }

    /**
     * The login that owns the token, or empty when absent, expired ({@code expires <= now}) or owned by a deleted
     * account. A deleted login is one in the {@code deleted_logins} tombstone (V065), matched case-insensitively as
     * account deletion and every create path match it: its records can outlive the deletion (a boot that never wired
     * this store, or 2.8.15 serving the same database), and must never sign it in again. One query, so a tombstone
     * that cannot be read fails the lookup like any other database error.
     */
    public Optional< String > ownerOf( final String token, final Instant now ) throws SQLException {
        return queryOne( "SELECT t.login_name FROM login_token t WHERE t.token_hash = ? AND t.expires > ? "
                + "AND NOT EXISTS ( SELECT 1 FROM deleted_logins d WHERE lower( d.login_name ) = lower( t.login_name ) )", ps -> {
            ps.setString( 1, hash( token ) );
            ps.setTimestamp( 2, Timestamp.from( now ) );
        }, rs -> rs.getString( 1 ) );
    }

    /** True when the record of this token was made by a single sign-on login; false when there is no record. */
    public boolean isFromSso( final String token ) throws SQLException {
        return queryOne( "SELECT origin FROM login_token WHERE token_hash = ?", ps -> ps.setString( 1, hash( token ) ),
                rs -> rs.getString( 1 ) ).filter( Origin.SSO.column()::equals ).isPresent();
    }

    /** The single sign-on login the record of this token came from; empty when it is not known or there is no record. */
    public Optional< SsoLogin > ssoLoginOf( final String token ) throws SQLException {
        return queryOne( "SELECT sso_issuer, sso_session, sso_subject, created, sso_id_token FROM login_token "
                + "WHERE token_hash = ? AND sso_issuer IS NOT NULL", ps -> ps.setString( 1, hash( token ) ),
                rs -> new SsoLogin( new ProviderSession( rs.getString( 1 ), rs.getString( 2 ), rs.getString( 3 ),
                        rs.getTimestamp( 4 ).toInstant() ), rs.getString( 5 ) ) );
    }

    public void delete( final String token ) throws SQLException {
        update( "DELETE FROM login_token WHERE token_hash = ?", ps -> ps.setString( 1, hash( token ) ) );
    }

    /** Deletes every record of exactly this login name; returns the count. */
    public int deleteFor( final String loginName ) throws SQLException {
        return update( "DELETE FROM login_token WHERE login_name = ?", ps -> ps.setString( 1, loginName ) );
    }

    /**
     * Deletes the records that came from a provider session that has ended, or from every session of its person when it
     * names no session; returns the count.
     */
    public int deleteFor( final ProviderSession ended ) throws SQLException {
        final boolean oneSession = ended.sid() != null;
        return update( "DELETE FROM login_token WHERE sso_issuer = ? AND "
                + ( oneSession ? "sso_session" : "sso_subject" ) + " = ?", ps -> {
            ps.setString( 1, ended.issuer() );
            ps.setString( 2, oneSession ? ended.sid() : ended.subject() );
        } );
    }

    /** Deletes expired records, but at most once an hour per store; returns the count (0 when skipped or failed, with a WARN). */
    public int scrubExpiredHourly( final Instant now ) {
        final Instant last = lastScrub.get();
        if( last != null && now.isBefore( last.plus( SCRUB_PERIOD ) ) || !lastScrub.compareAndSet( last, now ) ) {
            return 0;
        }
        try {
            return scrubExpired( now );
        } catch( final SQLException | RuntimeException e ) {
            LOG.warn( "Could not scrub expired remember-me records; will retry in an hour: {}", e.getMessage(), e );
            return 0;
        }
    }

    /** Deletes records with {@code expires <= now}; returns the count. */
    public int scrubExpired( final Instant now ) throws SQLException {
        return update( "DELETE FROM login_token WHERE expires <= ?", ps -> ps.setTimestamp( 1, Timestamp.from( now ) ) );
    }

    private static void bindRecord( final java.sql.PreparedStatement ps, final String token, final String loginName,
                                    final Origin origin, final Instant expires ) throws SQLException {
        ps.setString( 1, hash( token ) );
        ps.setString( 2, loginName );
        ps.setString( 3, origin.column() );
        ps.setTimestamp( 4, Timestamp.from( expires ) );
    }

    /** Lowercase hex SHA-256 of the token's UTF-8 bytes. */
    static String hash( final String token ) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance( "SHA-256" ).digest( token.getBytes( StandardCharsets.UTF_8 ) ) );
        } catch ( final NoSuchAlgorithmException e ) {
            throw new IllegalStateException( "SHA-256 unavailable", e );
        }
    }
}
