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
package com.wikantik.mcp.tools;

import com.wikantik.api.content.ContentWarningSink;
import com.wikantik.api.frontmatter.schema.FrontmatterWarningSink;

import java.util.Map;

/** The save-warning sinks' clear-before and drain-after sequence shared by {@code update_page} and {@code write_pages}. */
final class SaveWarnings {

    private SaveWarnings() {
    }

    /** The warning a save that stored the page but failed its post-save handling carries (as the REST API's). */
    static com.wikantik.api.frontmatter.schema.FieldViolation postSaveFailed() {
        return com.wikantik.api.frontmatter.schema.FieldViolation.of( null,
            com.wikantik.api.frontmatter.schema.Severity.WARNING, "post_save_failed",
            "Saved; post-save processing failed and some derived data (search index, references) may lag." );
    }

    /** Empties both sinks so a save starts with no warnings from an earlier one. */
    static void clear() {
        FrontmatterWarningSink.clear();
        ContentWarningSink.clear();
    }

    /** Drains both sinks into {@code entry} as {@code frontmatterWarnings} then {@code mathWarnings}, when non-empty. */
    static void attach( final Map< String, Object > entry, final String pageName ) {
        attach( entry, pageName, java.util.List.of() );
    }

    /** As {@link #attach(Map, String)}, with {@code extra} warnings (computed by the tool) listed after the sink's. */
    static void attach( final Map< String, Object > entry, final String pageName,
                        final java.util.List< com.wikantik.api.frontmatter.schema.FieldViolation > extra ) {
        final var fmWarnings = new java.util.ArrayList<>( FrontmatterWarningSink.drain( pageName ) );
        fmWarnings.addAll( extra );
        if ( !fmWarnings.isEmpty() ) {
            entry.put( "frontmatterWarnings", fmWarnings );
        }
        final var mathWarnings = ContentWarningSink.drain();
        if ( !mathWarnings.isEmpty() ) {
            entry.put( "mathWarnings", mathWarnings );
        }
    }

    private static final java.util.regex.Pattern UNRESOLVED_REF =
        java.util.regex.Pattern.compile( "^related page '(.*)' does not resolve" );

    /**
     * Drops from {@code entry} each {@code related.unresolved} warning naming one of {@code created}, the pages
     * the batch really created; a sibling that failed leaves its warning in place.
     */
    @SuppressWarnings( "unchecked" )
    static void dropResolvedByBatch( final Map< String, Object > entry, final java.util.Set< String > created ) {
        if ( entry.get( "frontmatterWarnings" ) instanceof java.util.List< ? > raw ) {
            final var kept = new java.util.ArrayList<>( (java.util.List< com.wikantik.api.frontmatter.schema.FieldViolation >) raw );
            kept.removeIf( w -> namesBatchSlug( w, created ) );
            if ( kept.isEmpty() ) {
                entry.remove( "frontmatterWarnings" );
            } else {
                entry.put( "frontmatterWarnings", kept );
            }
        }
    }

    private static boolean namesBatchSlug( final com.wikantik.api.frontmatter.schema.FieldViolation w,
                                           final java.util.Set< String > batchSlugs ) {
        if ( batchSlugs.isEmpty() || !"related.unresolved".equals( w.code() ) || w.message() == null ) {
            return false;
        }
        final var m = UNRESOLVED_REF.matcher( w.message() );
        return m.find() && batchSlugs.contains( m.group( 1 ) );
    }
}
