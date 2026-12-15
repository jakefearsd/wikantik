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
package com.wikantik.knowledge.bundle;

import com.wikantik.search.hybrid.HybridFuser;
import com.wikantik.util.TextUtil;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Locale;
import java.util.Properties;
import java.util.Set;

/**
 * A second fuser for queries of few terms. Identifier-like queries ("WIP limit", a config key) are
 * lexical by nature, so the bundle may weight BM25 differently for them than for questions. Off by default;
 * when off, or for a longer query, {@link #pick} returns the caller's own fuser.
 *
 * @param enabled  whether short queries get {@code fuser}
 * @param maxTerms the longest query, in {@link #termCount terms}, that counts as short
 * @param fuser    the fuser short queries use
 */
public record ShortQueryFusion( boolean enabled, int maxTerms, HybridFuser fuser ) {

    private static final Logger LOG = LogManager.getLogger( ShortQueryFusion.class );

    private static final String KEY_ENABLED = "wikantik.bundle.bm25.short_query.enabled";
    private static final String KEY_BM25_WEIGHT = "wikantik.bundle.bm25.short_query.bm25_weight";
    private static final String KEY_DENSE_WEIGHT = "wikantik.bundle.bm25.short_query.dense_weight";
    private static final String KEY_MAX_TERMS = "wikantik.bundle.bm25.short_query.max_terms";
    private static final Set< String > BOOLEAN_WORDS = Set.of( "true", "false", "yes", "no", "on", "off" );
    private static final int DEFAULT_MAX_TERMS = 3;

    public static ShortQueryFusion disabled() {
        return new ShortQueryFusion( false, DEFAULT_MAX_TERMS, null );
    }

    /**
     * A term is a whitespace-separated token holding at least one letter or digit, so "wikantik.cors.allowedorigins"
     * is one term and a lone "-" or "/" is none.
     */
    public static int termCount( final String query ) {
        if ( query == null ) return 0;
        int terms = 0;
        for ( final String token : query.strip().split( "\\s+" ) ) {
            if ( token.codePoints().anyMatch( Character::isLetterOrDigit ) ) terms++;
        }
        return terms;
    }

    /** {@code normal} (the same instance) unless enabled and the query has between one and {@code maxTerms} terms. */
    public HybridFuser pick( final String query, final HybridFuser normal ) {
        if ( !enabled || fuser == null ) return normal;
        final int terms = termCount( query );
        return terms >= 1 && terms <= maxTerms ? fuser : normal;
    }

    /** Reads the {@code wikantik.bundle.bm25.short_query.*} keys; a malformed value logs a WARN and uses its default. */
    public static ShortQueryFusion from( final Properties props, final int rrfK, final int truncate ) {
        final boolean enabled = booleanKey( props );
        final double bm25 = doubleKey( props, KEY_BM25_WEIGHT );
        final double dense = doubleKey( props, KEY_DENSE_WEIGHT );
        final int maxTerms = intKey( props );
        return new ShortQueryFusion( enabled, maxTerms, new HybridFuser( rrfK, bm25, dense, truncate ) );
    }

    private static boolean booleanKey( final Properties props ) {
        final String raw = TextUtil.getStringProperty( props, KEY_ENABLED, "false" );
        if ( !BOOLEAN_WORDS.contains( raw.strip().toLowerCase( Locale.ROOT ) ) ) {
            LOG.warn( "{}='{}' is not a boolean; using false", KEY_ENABLED, raw );
            return false;
        }
        return TextUtil.getBooleanProperty( props, KEY_ENABLED, false );
    }

    private static double doubleKey( final Properties props, final String key ) {
        final String raw = TextUtil.getStringProperty( props, key, "1.0" );
        try {
            final double v = Double.parseDouble( raw.strip() );
            if ( Double.isFinite( v ) && v >= 0.0 ) return v;
            LOG.warn( "{}='{}' must be a finite number of at least 0; using 1.0", key, raw );
            return 1.0;
        } catch ( final NumberFormatException e ) {
            LOG.warn( "{}='{}' is not a number; using 1.0", key, raw );
            return 1.0;
        }
    }

    private static int intKey( final Properties props ) {
        final String raw = TextUtil.getStringProperty( props, KEY_MAX_TERMS, String.valueOf( DEFAULT_MAX_TERMS ) );
        try {
            final int v = Integer.parseInt( raw.strip() );
            if ( v >= 1 ) return v;
            LOG.warn( "{}='{}' must be at least 1; using {}", KEY_MAX_TERMS, raw, DEFAULT_MAX_TERMS );
            return DEFAULT_MAX_TERMS;
        } catch ( final NumberFormatException e ) {
            LOG.warn( "{}='{}' is not an integer; using {}", KEY_MAX_TERMS, raw, DEFAULT_MAX_TERMS );
            return DEFAULT_MAX_TERMS;
        }
    }
}
