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
package com.wikantik.auth.apikeys;

import java.util.function.BooleanSupplier;
import com.github.benmanes.caffeine.cache.stats.CacheStats;
import com.wikantik.jdbc.Jdbc;
import com.wikantik.jdbc.SqlBinder;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.sql.DataSource;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * DB-backed store for API keys used by the MCP and OpenAPI tool servers.
 *
 * <p>Each key is bound to a Wikantik principal ({@code login_name}). The
 * access filters resolve an incoming Bearer token by SHA-256 hashing it and
 * looking it up in {@code api_keys}; on match they install that principal on
 * the request for attribution and the audit trail. They do not open a wiki
 * session for it: the session of such a stateless request is the anonymous
 * guest, so {@code /tools/*} and the knowledge MCP evaluate page view ACLs as for
 * a signed-out reader (not as that principal), and the admin MCP performs no
 * per-user page checks. The one thing a key changes about viewing is its scope: from
 * {@link Scope#MCP_AGENT} up, the knowledge MCP also shows private clusters.
 *
 * <p>Tokens are generated as {@code wkk_} + 32 random bytes, base64url
 * encoded. Plaintext is shown to the operator once at creation time and is
 * never persisted — only the SHA-256 hash is stored. SHA-256 is sufficient
 * because the token carries 256 bits of entropy; a slow hash (bcrypt) would
 * add cost without security benefit against a brute-force attacker.
 */
public class ApiKeyService {

    private static final Logger LOG = LogManager.getLogger( ApiKeyService.class );

    /** Prefix for generated plaintext tokens — makes secret-scanning and debugging easier. */
    public static final String TOKEN_PREFIX = "wkk_";

    private static final String TABLE = "api_keys";
    private static final String SELECT = "SELECT id, key_hash, principal_login, label, scope, created_at, created_by,"
            + " last_used_at, revoked_at, revoked_by, token_issuer, token_subject, token_page_type FROM " + TABLE;
    private static final int TOKEN_BYTES = 32;
    private static final String UNIQUE_VIOLATION = "23505";

    private final Jdbc jdbc;
    private final SecureRandom rng = new SecureRandom();

    private final VerifiedKeys verified = new VerifiedKeys( this::touchLastUsed );

    /**
     * Installs the gate for the last-used touch ({@code Ha::isActive} in production): a standby verifies keys but never
     * writes. The default is always-true.
     */
    public void setTouchGate( final BooleanSupplier touchGate ) {
        verified.setTouchGate( touchGate );
    }

    public ApiKeyService( final DataSource dataSource ) {
        this.jdbc = new Jdbc( dataSource );
    }

    /**
     * Scopes a generated key can be restricted to.
     *
     * <p>The MCP scopes form a hierarchy (via {@link #mcpRank}) so a higher-privilege
     * key satisfies a lower-privilege requirement: {@code MCP_READ ⊂ MCP_AGENT ⊂ MCP_ADMIN}.
     * {@code MCP_ADMIN} is the full admin scope. Its wire value was {@code "mcp"} until
     * 2.4.54; that name is still accepted as an alias (see {@link #isLegacyWire}) so keys
     * minted earlier keep full admin access, and each use of one is reported by
     * {@link LegacyScopeUseLog}. {@code MCP_READ} is confined to the read-only, ACL-gated
     * {@code /knowledge-mcp} endpoint. {@code TOOLS} (the OpenAPI {@code /tools/*} surface)
     * is orthogonal and matches only itself; {@code ALL} matches every scope except {@code ATTEST}, which only an
     * {@code attest} key satisfies.</p>
     *
     * <p>{@link #UNKNOWN} is not a scope anyone can hold or request: it is what a stored row whose scope text this
     * build does not recognise reads as. It keeps a row whose scope this build does not know (a later release's new
     * scope after a rollback, say) from failing the request that reads it. Such a key matches nothing, itself
     * included.</p>
     */
    public enum Scope {
        /** Knowledge consumer: read + search over ACL-gated content ({@code /knowledge-mcp}). */
        MCP_READ( "mcp_read", 1 ),
        /**
         * Coding agent: everything {@link #MCP_READ} reaches, plus the pages of private clusters. Only an
         * administrator may issue one ({@code mcp_read} keys are self-service, so they never open a private cluster).
         */
        MCP_AGENT( "mcp_agent", 2 ),
        /** Full admin MCP surface ({@code /wikantik-admin-mcp}); legacy wire value {@code "mcp"}. */
        MCP_ADMIN( "mcp_admin", 3 ),
        TOOLS( "tools", 0 ),
        ALL( "all", 0 ),
        /**
         * A calling product that records design approvals (wiki page SimpleAgilityDesignApprovalApi, DPA-01).
         * Stands alone: only an {@code attest} key satisfies it, {@link #ALL} included in the refusal, and it
         * satisfies nothing else. Only an administrator issues one, on {@code /admin/apikeys}.
         */
        ATTEST( "attest", 0 ),
        /** A stored scope text this build does not know; matches no scope and can never be minted or requested. */
        UNKNOWN( "unknown", 0 );

        /** The name {@link #MCP_ADMIN} had before 2.4.54; still accepted. */
        private static final String LEGACY_MCP_ADMIN_WIRE = "mcp";

        private final String wire;
        /** Rank within the MCP family (1..3); {@code 0} for non-MCP scopes. */
        private final int mcpRank;

        Scope( final String wire, final int mcpRank ) { this.wire = wire; this.mcpRank = mcpRank; }
        public String wire() { return wire; }

        /** Comma-separated wire names of every valid scope, for error messages. */
        public static String validWireNames() {
            return java.util.Arrays.stream( values() ).filter( s -> s != UNKNOWN ).map( Scope::wire )
                    .collect( java.util.stream.Collectors.joining( ", " ) );
        }

        private boolean isMcpFamily() { return mcpRank > 0; }

        /**
         * True if a key holding <em>this</em> scope may access a surface/tool that
         * requires {@code required}. {@code ATTEST} is satisfied only by {@code ATTEST} and satisfies nothing
         * else; {@code ALL} covers every other scope; within the MCP
         * family a higher rank covers a lower one; otherwise the scopes must be equal.
         */
        public boolean matches( final Scope required ) {
            if ( this == UNKNOWN || required == UNKNOWN ) {
                return false;
            }
            if ( this == ATTEST || required == ATTEST ) {
                return this == required;
            }
            if ( this == ALL ) {
                return true;
            }
            if ( this.isMcpFamily() && required.isMcpFamily() ) {
                return this.mcpRank >= required.mcpRank;
            }
            return this == required;
        }
        public static Scope fromWire( final String wire ) {
            if ( wire == null ) return ALL;
            if ( isLegacyWire( wire ) ) return MCP_ADMIN;
            for ( final Scope s : values() ) {
                if ( s != UNKNOWN && s.wire.equalsIgnoreCase( wire.trim() ) ) return s;
            }
            throw new IllegalArgumentException( "Unknown scope: " + wire );
        }

        /**
         * Reads a scope text out of the key store. Unlike {@link #fromWire} it never throws and never widens: text
         * this build does not know (or a missing value) reads as {@link #UNKNOWN}, which matches nothing.
         */
        static Scope fromStored( final String stored ) {
            if ( stored == null ) {
                return UNKNOWN;
            }
            try {
                return fromWire( stored );
            } catch ( final IllegalArgumentException e ) {
                LOG.debug( "Stored API key scope '{}' is not a known scope; the key matches no scope", stored );
                return UNKNOWN;
            }
        }

        /** True for the pre-2.4.54 name of {@link #MCP_ADMIN}, {@code "mcp"}. */
        public static boolean isLegacyWire( final String wire ) {
            return wire != null && LEGACY_MCP_ADMIN_WIRE.equalsIgnoreCase( wire.trim() );
        }
    }

    /** Who a program is, as its access token says: the token's issuer and its subject there. */
    public record ServiceIdentity( String issuer, String subject ) { }

    /**
     * What a calling program's record says of the program: who it is, and the one page type it may read
     * ({@code pageType}, as written in frontmatter; null for no such limit).
     */
    public record Service( ServiceIdentity identity, String pageType ) { }

    /**
     * A key record as stored (no plaintext), or the record of a program that brings an access token instead of a key: then
     * {@code service} says who it is and what it is limited to, {@code label} is its client's name and {@code keyHash} is null.
     */
    public record Record(
            int id,
            String keyHash,
            String principalLogin,
            String label,
            Scope scope,
            Instant createdAt,
            String createdBy,
            Instant lastUsedAt,
            Instant revokedAt,
            String revokedBy,
            /** True when the row stores the scope under its pre-2.4.54 name {@code "mcp"}. */
            boolean legacyScope,
            /** Set for a program that brings an access token; null for a key. */
            Service service
    ) {
        public boolean isActive() { return revokedAt == null; }

        /** True for a program that brings an access token instead of a key. */
        public boolean isService() { return service != null; }

        private static Record of( final ResultSet rs ) throws SQLException {
            final String scope = rs.getString( "scope" );
            final Scope parsed = Scope.fromStored( scope );
            return new Record(
                    rs.getInt( "id" ),
                    rs.getString( "key_hash" ),
                    rs.getString( "principal_login" ),
                    rs.getString( "label" ),
                    parsed,
                    rs.getTimestamp( "created_at" ).toInstant(),
                    rs.getString( "created_by" ),
                    toInstant( rs.getTimestamp( "last_used_at" ) ),
                    toInstant( rs.getTimestamp( "revoked_at" ) ),
                    rs.getString( "revoked_by" ),
                    Scope.isLegacyWire( scope ),
                    rs.getString( "token_subject" ) == null ? null
                            : new Service( new ServiceIdentity( rs.getString( "token_issuer" ), rs.getString( "token_subject" ) ),
                                    rs.getString( "token_page_type" ) )
            );
        }

        private static Instant toInstant( final Timestamp ts ) {
            return ts != null ? ts.toInstant() : null;
        }
    }

    /**
     * The key store could not be read, so whether a token is valid is unknown. Never cached: the next call reads the
     * database again. Access filters answer it with a retryable 503, never with "invalid key".
     */
    public static final class LookupFailedException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public LookupFailedException( final Throwable cause ) {
            super( "API key lookup failed", cause );
        }
    }

    /** Result of a successful {@link #generate} call: the plaintext token + its stored record. */
    public record Generated( String plaintext, Record record ) { }

    /**
     * Generates a new random token, persists its hash, and returns both the
     * plaintext (for one-time display to the operator) and the stored record.
     *
     * @throws IllegalArgumentException if {@code scope} is null or {@link Scope#UNKNOWN}, or {@code principalLogin} is blank
     * @throws IllegalStateException if the key cannot be stored
     */
    public Generated generate( final String principalLogin,
                               final String label,
                               final Scope scope,
                               final String createdBy ) {
        if ( scope == null || scope == Scope.UNKNOWN ) {
            throw new IllegalArgumentException( "A key needs a known scope" );
        }
        if ( principalLogin == null || principalLogin.isBlank() ) {
            throw new IllegalArgumentException( "principalLogin is required" );
        }
        final String plaintext = newToken();
        final String hash = sha256Hex( plaintext );
        final Instant createdAt = Instant.now();
        final String sql = "INSERT INTO " + TABLE
                + " (key_hash, principal_login, label, scope, created_at, created_by)"
                + " VALUES (?, ?, ?, ?, ?, ?)";
        try {
            final int id = jdbc.insertReturningKey( sql, ps -> {
                ps.setString( 1, hash );
                ps.setString( 2, principalLogin );
                ps.setString( 3, label );
                ps.setString( 4, scope.wire() );
                ps.setTimestamp( 5, Timestamp.from( createdAt ) );
                ps.setString( 6, createdBy );
            }, rs -> rs.getInt( 1 ) ).orElseThrow( () -> new SQLException( "INSERT yielded no generated key" ) );
            final Record record = new Record( id, hash, principalLogin, label,
                    scope, createdAt, createdBy, null, null, null, false, null );
            return new Generated( plaintext, record );
        } catch ( final SQLException e ) {
            // LOG.error justified: key generation failure blocks operator admin work and becomes HTTP 500.
            LOG.error( "Failed to generate API key for {}: {}", principalLogin, e.getMessage() );
            throw new IllegalStateException( "API key generation failed", e );
        }
    }

    /**
     * Looks up an active key by its plaintext bearer token. Returns empty for
     * unknown tokens or revoked keys. Updates {@code last_used_at} asynchronously
     * on a cache miss (approximately once per {@value VerifiedKeys#TTL_SECONDS} seconds
     * per key); cache hits do zero DB work.
     *
     * @throws LookupFailedException when the key store cannot be read; that outcome is not cached
     */
    public Optional< Record > verify( final String plaintext ) {
        if ( plaintext == null || plaintext.isEmpty() ) {
            return Optional.empty();
        }
        final String hash = sha256Hex( plaintext );
        return cached( hash, " WHERE key_hash = ? AND revoked_at IS NULL", ps -> ps.setString( 1, hash ) );
    }

    /**
     * The active record of the program a checked access token names; empty when it has none. Cached and touched as
     * {@link #verify} does.
     *
     * @throws LookupFailedException when the key store cannot be read; that outcome is not cached
     */
    public Optional< Record > findService( final ServiceIdentity caller ) {
        return cached( cacheKey( caller ), " WHERE token_issuer = ? AND token_subject = ? AND revoked_at IS NULL", ps -> {
            ps.setString( 1, caller.issuer() );
            ps.setString( 2, caller.subject() );
        } );
    }

    /** No SHA-256 in hex, so never a key's. */
    private static String cacheKey( final ServiceIdentity caller ) {
        return "service " + caller.issuer() + " " + caller.subject();
    }

    private Optional< Record > cached( final String credential, final String where, final SqlBinder binder ) {
        return verified.get( credential, () -> {
            try {
                return jdbc.queryOne( SELECT + where, binder, Record::of );
            } catch ( final SQLException | RuntimeException e ) {
                // Thrown out of the cache's loader, so nothing is kept for this credential.
                LOG.warn( "API key verify failed (not cached; answered as retryable): {}", e.getMessage() );
                throw new LookupFailedException( e );
            }
        } );
    }

    /**
     * Makes the record of a program that brings an access token (ICL-12). It may hold {@link Scope#MCP_READ} or
     * {@link Scope#MCP_AGENT}, the two that say what a reader of pages sees: no path that asks for more takes such a token.
     *
     * @param name  the client's name at the identity provider, shown as the record's label
     * @param owner the login of the account that answers for the program
     * @param pageType the one page type it may read, one of {@link ServiceRules#pageTypeNames()}; null for no such limit
     * @return the record; empty when this caller has an active one
     * @throws IllegalArgumentException for a blank value, another scope or an unknown page type
     * @throws IllegalStateException if it cannot be stored
     */
    public Optional< Record > registerService( final ServiceIdentity caller, final String name, final String owner,
                                               final Scope scope, final String pageType, final String createdBy ) {
        ServiceRules.check( caller, name, owner, scope, pageType );
        final Instant createdAt = Instant.now();
        try {
            final int id = jdbc.insertReturningKey( "INSERT INTO " + TABLE
                    + " (token_issuer, token_subject, principal_login, label, scope, created_at, created_by, token_page_type)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)", ps -> {
                        ps.setString( 1, caller.issuer() );
                        ps.setString( 2, caller.subject() );
                        ps.setString( 3, owner );
                        ps.setString( 4, name );
                        ps.setString( 5, scope.wire() );
                        ps.setTimestamp( 6, Timestamp.from( createdAt ) );
                        ps.setString( 7, createdBy );
                        ps.setString( 8, pageType );
                    }, rs -> rs.getInt( 1 ) ).orElseThrow( () -> new SQLException( "INSERT yielded no generated key" ) );
            verified.forget( cacheKey( caller ) ); // it may hold the answer from before there was a record
            return Optional.of( new Record( id, null, owner, name, scope, createdAt, createdBy, null, null, null, false, new Service( caller, pageType ) ) );
        } catch ( final SQLException e ) {
            if ( UNIQUE_VIOLATION.equals( e.getSQLState() ) ) {
                LOG.info( "The calling program {} has an active record already", name );
                return Optional.empty();
            }
            // LOG.error justified: as in generate.
            LOG.error( "Failed to register the calling program {}: {}", name, e.getMessage() );
            throw new IllegalStateException( "Registering the calling program failed", e );
        }
    }

    /** Test/metrics hook: stats for the verify cache. */
    public CacheStats verifyCacheStats() {
        return verified.stats();
    }

    /** Lists all keys (active and revoked), newest first. */
    public List< Record > list() {
        final String sql = SELECT + " ORDER BY created_at DESC";
        try {
            return jdbc.query( sql, SqlBinder.NONE, Record::of );
        } catch ( final SQLException e ) {
            LOG.warn( "API key list failed: {}", e.getMessage() );
            return new ArrayList<>();
        }
    }

    /** Lists a principal's ACTIVE keys, newest first. */
    public List< Record > listByPrincipal( final String principalLogin ) {
        final String sql = SELECT
                + " WHERE principal_login = ? AND revoked_at IS NULL"
                + " ORDER BY created_at DESC";
        try {
            return jdbc.query( sql, ps -> ps.setString( 1, principalLogin ), Record::of );
        } catch ( final SQLException e ) {
            LOG.warn( "API key listByPrincipal failed for '{}': {}", principalLogin, e.getMessage() );
            return new ArrayList<>();
        }
    }

    /** Looks up a key by id (active or revoked); empty if not found. */
    public Optional< Record > findById( final int id ) {
        final String sql = SELECT + " WHERE id = ?";
        try {
            return jdbc.queryOne( sql, ps -> ps.setInt( 1, id ), Record::of );
        } catch ( final SQLException e ) {
            LOG.warn( "API key findById failed for id={}: {}", id, e.getMessage() );
            return Optional.empty();
        }
    }

    /**
     * Marks a key as revoked. No-op if the key is already revoked or does
     * not exist. Returns {@code true} if the call actually revoked the key.
     * Immediately evicts the key from the verify cache so the revocation
     * takes effect on the next request rather than waiting for TTL expiry.
     */
    public boolean revoke( final int id, final String revokedBy ) {
        final String sql = "UPDATE " + TABLE
                + " SET revoked_at = ?, revoked_by = ?"
                + " WHERE id = ? AND revoked_at IS NULL";
        try {
            final boolean revoked = jdbc.update( sql, ps -> {
                ps.setTimestamp( 1, Timestamp.from( Instant.now() ) );
                ps.setString( 2, revokedBy );
                ps.setInt( 3, id );
            } ) > 0;
            if ( revoked ) {
                verified.forget( id );
            }
            return revoked;
        } catch ( final SQLException e ) {
            LOG.warn( "API key revoke failed for id={}: {}", id, e.getMessage() );
            return false;
        }
    }

    /**
     * Soft-revokes all active API keys owned by {@code principalLogin}, best-effort: a database failure is
     * logged and swallowed. Use {@link #revokeAllForPrincipalOrThrow} where a surviving key must block the
     * caller (account deletion).
     */
    public void revokeAllForPrincipal( final String principalLogin ) {
        try {
            revokeAllForPrincipalOrThrow( principalLogin );
        } catch ( final SQLException e ) {
            LOG.warn( "revokeAllForPrincipal failed for '{}': {}", principalLogin, e.getMessage(), e );
        }
    }

    /**
     * Soft-revokes all active API keys owned by {@code principalLogin} so that outstanding bearer tokens stop
     * working immediately rather than lingering until their natural expiry. Already-revoked keys are unaffected
     * ({@code revoked_at IS NULL} gates the UPDATE). The in-process verify cache is also cleared.
     *
     * @throws SQLException if the UPDATE fails — the keys may still be live
     */
    public void revokeAllForPrincipalOrThrow( final String principalLogin ) throws SQLException {
        final String sql = "UPDATE " + TABLE
                + " SET revoked_at = ?"
                + " WHERE principal_login = ? AND revoked_at IS NULL";
        final int count = jdbc.update( sql, ps -> {
            ps.setTimestamp( 1, Timestamp.from( Instant.now() ) );
            ps.setString( 2, principalLogin );
        } );
        // Evict any cached verify entries whose id we know so the revocation
        // takes effect without waiting for TTL expiry.
        verified.forgetEveryRecord();
        LOG.info( "Revoked {} API key(s) for principal '{}'", count, principalLogin );
    }

    /** Generates a new plaintext token: prefix + 32 random bytes (base64url). */
    private String newToken() {
        final byte[] raw = new byte[ TOKEN_BYTES ];
        rng.nextBytes( raw );
        return TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString( raw );
    }

    private void touchLastUsed( final int id ) {
        final String sql = "UPDATE " + TABLE + " SET last_used_at = ? WHERE id = ?";
        try {
            jdbc.update( sql, ps -> {
                ps.setTimestamp( 1, Timestamp.from( Instant.now() ) );
                ps.setInt( 2, id );
            } );
        } catch ( final SQLException e ) {
            LOG.warn( "Could not update last_used_at for id={}: {}", id, e.getMessage() );
        }
    }

    /** Lower-case hex SHA-256 of a plaintext token: the form stored in {@code key_hash} and used as the verify-cache key. */
    public static String sha256Hex( final String input ) {
        try {
            final MessageDigest md = MessageDigest.getInstance( "SHA-256" );
            final byte[] digest = md.digest( input.getBytes( StandardCharsets.UTF_8 ) );
            return java.util.HexFormat.of().formatHex( digest );
        } catch ( final NoSuchAlgorithmException e ) {
            throw new IllegalStateException( "SHA-256 unavailable", e );
        }
    }
}
