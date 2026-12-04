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
package com.wikantik.knowledge.querylog;

import java.util.function.BooleanSupplier;
import com.wikantik.api.querylog.ActorType;
import com.wikantik.api.querylog.QueryLogService;
import com.wikantik.api.querylog.SourceSurface;
import com.wikantik.jdbc.Jdbc;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.sql.DataSource;
import java.sql.Types;
import java.util.concurrent.Executor;

/**
 * JDBC {@link QueryLogService}. The write is dispatched to an injected {@link Executor}
 * (production: a bounded single-thread pool) so it never runs on the retrieval request
 * thread, and every failure is swallowed with a {@code LOG.warn} — a flaky log can never
 * slow or break search. No-op when disabled or the query text is blank.
 */
public final class JdbcQueryLogService implements QueryLogService {

    private static final Logger LOG = LogManager.getLogger( JdbcQueryLogService.class );

    private static final String INSERT_SQL =
        "INSERT INTO retrieval_query_log "
        + "(query_text, actor_type, source_surface, result_count, coverage, session_hash) "
        + "VALUES (?, ?, ?, ?, ?, ?)";

    // Updates clicked_rank on the most recent matching row for this session + query text.
    // The subquery scopes the UPDATE to exactly one row (the latest match) so a repeat search
    // for the same text in the same session can never overwrite an earlier click's rank.
    private static final String RECORD_CLICK_SQL =
        "UPDATE retrieval_query_log SET clicked_rank = ? WHERE id = ("
        + "  SELECT id FROM retrieval_query_log WHERE session_hash = ? AND query_text = ? "
        + "  ORDER BY created_at DESC LIMIT 1"
        + ")";

    private final Jdbc jdbc;
    private final boolean enabled;
    private final Executor executor;
    private final BooleanSupplier mayRun;

    public JdbcQueryLogService( final DataSource dataSource, final boolean enabled, final Executor executor ) {
        this( dataSource, enabled, executor, () -> true );
    }

    /** As above; a record is dropped at submit while {@code mayRun} is false ({@code Ha::isActive} in production). */
    public JdbcQueryLogService( final DataSource dataSource, final boolean enabled, final Executor executor,
                                final BooleanSupplier mayRun ) {
        this.jdbc = new Jdbc( dataSource );
        this.enabled = enabled;
        this.executor = executor;
        this.mayRun = mayRun;
    }

    @Override
    public void log( final String query, final ActorType actor, final SourceSurface surface,
                     final Integer resultCount ) {
        log( query, actor, surface, resultCount, null, null );
    }

    @Override
    public void log( final String query, final ActorType actor, final SourceSurface surface,
                     final Integer resultCount, final String coverage, final String sessionHash ) {
        if ( !enabled || query == null || query.isBlank() ) {
            return;
        }
        if ( !mayRun.getAsBoolean() ) {
            LOG.debug( "Query-log record dropped: container is not active" );
            return;
        }
        try {
            executor.execute( () -> insert( query, actor, surface, resultCount, coverage, sessionHash ) );
        } catch ( final RuntimeException e ) {
            // e.g. RejectedExecutionException when the queue is saturated — drop, never propagate.
            LOG.warn( "Query-log dispatch dropped for surface={}: {}", surface, e.getMessage() );
        }
    }

    @Override
    public void recordClick( final String sessionHash, final String queryText, final int rank ) {
        if ( !enabled || sessionHash == null || sessionHash.isBlank()
                || queryText == null || queryText.isBlank() ) {
            return;
        }
        if ( !mayRun.getAsBoolean() ) {
            LOG.debug( "Query-log click dropped: container is not active" );
            return;
        }
        try {
            executor.execute( () -> updateClickedRank( sessionHash, queryText, rank ) );
        } catch ( final RuntimeException e ) {
            LOG.warn( "Query-log click dispatch dropped for session={}: {}", sessionHash, e.getMessage() );
        }
    }

    private void insert( final String query, final ActorType actor, final SourceSurface surface,
                         final Integer resultCount, final String coverage, final String sessionHash ) {
        try {
            jdbc.update( INSERT_SQL, ps -> {
                ps.setString( 1, query );
                ps.setString( 2, actor.wire() );
                ps.setString( 3, surface.wire() );
                if ( resultCount == null ) {
                    ps.setNull( 4, Types.INTEGER );
                } else {
                    ps.setInt( 4, resultCount );
                }
                if ( coverage == null ) {
                    ps.setNull( 5, Types.VARCHAR );
                } else {
                    ps.setString( 5, coverage );
                }
                if ( sessionHash == null ) {
                    ps.setNull( 6, Types.VARCHAR );
                } else {
                    ps.setString( 6, sessionHash );
                }
            } );
        } catch ( final Exception e ) {
            LOG.warn( "Query-log write failed for surface={}: {}", surface, e.getMessage() );
        }
    }

    private void updateClickedRank( final String sessionHash, final String queryText, final int rank ) {
        try {
            final int updated = jdbc.update( RECORD_CLICK_SQL, ps -> {
                ps.setInt( 1, rank );
                ps.setString( 2, sessionHash );
                ps.setString( 3, queryText );
            } );
            if ( updated == 0 ) {
                LOG.warn( "Query-log click had no matching row for session={} query='{}'",
                    sessionHash, queryText );
            }
        } catch ( final Exception e ) {
            LOG.warn( "Query-log click write failed for session={}: {}", sessionHash, e.getMessage() );
        }
    }
}
