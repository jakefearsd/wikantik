package com.wikantik.agentreports;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Files and lists agent reports: validates, enforces a per-filer hourly allowance, then stores.
 * The allowance is a sliding window kept in memory (per process); every attempt counts, valid or not.
 */
public final class AgentReportService {

    /** Length of the sliding window that {@code maxPerHourPerKey} is counted over. */
    private static final Duration RATE_WINDOW = Duration.ofHours( 1 );

    private final AgentReportStore store;
    private final int maxPerHourPerKey;
    private final Clock clock;
    /** Attempt times per filer, oldest first; one entry per filer ever seen. Guarded by {@code this} (see {@link #admit}). */
    private final Map< String, Deque< Instant > > attempts = new HashMap<>();

    /** @param maxPerHourPerKey attempts allowed per filer per hour; zero or less disables the limit */
    public AgentReportService( final AgentReportStore store, final int maxPerHourPerKey, final Clock clock ) {
        this.store = store;
        this.maxPerHourPerKey = maxPerHourPerKey;
        this.clock = clock;
    }

    /**
     * Files one report. The attempt is counted against the filer's allowance before validation, so a refused
     * filing also uses up an attempt.
     *
     * @param args  the agent-supplied arguments, validated by {@link AgentReportValidator}
     * @param filer the server-known identity; its {@code filedBy} is the rate-limit key
     * @return {@link FileResult.RateLimited}, {@link FileResult.Refused} or {@link FileResult.Filed}
     */
    public FileResult file( final Map< String, Object > args, final Filer filer ) {
        final Instant now = clock.instant();
        final long retry = admit( filer.filedBy(), now );
        if ( retry > 0 ) {
            return new FileResult.RateLimited( retry );
        }
        final Validation v = AgentReportValidator.validate( args );
        if ( !v.isOk() ) {
            return new FileResult.Refused( v.reasons() );
        }
        return new FileResult.Filed( store.insert( v.draft().filedAt( now ), filer ) );
    }

    /** Reports matching {@code query}, newest first. */
    public List< AgentReport > list( final ReportQuery query ) {
        return store.list( query );
    }

    /** Records an attempt; returns 0 if admitted, else the seconds until the oldest attempt leaves the window. */
    private synchronized long admit( final String key, final Instant now ) {
        if ( maxPerHourPerKey <= 0 ) {
            return 0;
        }
        final Deque< Instant > recent = attempts.computeIfAbsent( key, k -> new ArrayDeque<>() );
        while ( !recent.isEmpty() && !recent.peekFirst().plus( RATE_WINDOW ).isAfter( now ) ) {
            recent.removeFirst();
        }
        if ( recent.size() >= maxPerHourPerKey ) {
            return Math.max( 1, Duration.between( now, recent.peekFirst().plus( RATE_WINDOW ) ).toSeconds() );
        }
        recent.addLast( now );
        return 0;
    }
}
