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

import java.util.List;
import java.util.Locale;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/**
 * The record identifiers in a retrieval query ({@code SA-92}, {@code ADR-0013}, {@code CVE-2026-1234}) and the
 * section headings they name. An embedding says almost nothing about such a token, so a section titled with one is
 * found by its heading and not by similarity. A page name ({@code HostDocker2}) is the same case, one level up.
 */
public final class QueryIdentifiers {

    /** More identifiers than this in one query are ignored. */
    static final int MAX = 3;

    /** Letters, then one or two hyphenated numbers, not part of a longer name ({@code my-SA-92-branch}). */
    private static final Pattern IDENTIFIER = Pattern.compile(
        "(?<![A-Za-z0-9_-])[A-Za-z][A-Za-z0-9]{0,9}(?:-[0-9]{1,6}){1,2}(?![A-Za-z0-9_-])" );

    /** A CamelCase word of at least two humps, the form of a page name, not part of a longer name. */
    private static final Pattern PAGE_NAME = Pattern.compile(
        "(?<![A-Za-z0-9_-])[A-Z][A-Za-z0-9]*[a-z0-9][A-Z][A-Za-z0-9]*(?![A-Za-z0-9_-])" );

    private QueryIdentifiers() { }

    /** The query's distinct identifiers in upper case, in query order, at most {@link #MAX}. */
    static List< String > in( final String query ) {
        if ( query == null ) {
            return List.of();
        }
        return IDENTIFIER.matcher( query ).results().map( MatchResult::group )
            .map( id -> id.toUpperCase( Locale.ROOT ) ).distinct().limit( MAX ).toList();
    }

    /** The query's distinct words that could be page names, in query order, at most {@link #MAX}. */
    static List< String > pageNamesIn( final String query ) {
        if ( query == null ) {
            return List.of();
        }
        return PAGE_NAME.matcher( query ).results().map( MatchResult::group ).distinct().limit( MAX ).toList();
    }

    /** Whether {@code query} holds the page's exact name, wherever it stands: {@link #MAX} limits lookups, not this test. */
    public static boolean namesPage( final String query, final String slug ) {
        return query != null && PAGE_NAME.matcher( query ).results().anyMatch( m -> m.group().equals( slug ) );
    }

    /**
     * A regular expression, valid in Java and in PostgreSQL, for a heading that starts with {@code identifier} and does
     * not continue it ({@code SA-9} does not match {@code SA-92: ...}). An identifier holds only letters, digits and
     * hyphens, so nothing needs escaping.
     */
    static String headingPattern( final String identifier ) {
        return "^" + identifier + "($|[^A-Za-z0-9])";
    }

    /** Whether the section's own heading (the last of its path) starts with an identifier in {@code query}. */
    public static boolean namesSection( final String query, final List< String > headingPath ) {
        return !headingPath.isEmpty() && in( query ).stream()
            .anyMatch( id -> names( id, headingPath ) );
    }

    static boolean names( final String identifier, final List< String > headingPath ) {
        return Pattern.compile( headingPattern( identifier ) )
            .matcher( headingPath.get( headingPath.size() - 1 ) ).find();
    }
}
