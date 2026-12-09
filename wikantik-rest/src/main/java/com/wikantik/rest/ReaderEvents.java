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
package com.wikantik.rest;

import org.apache.logging.log4j.CloseableThreadContext;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.HashMap;
import java.util.Map;

/**
 * Structured reader-behaviour events for the observability plane (decision SA-41): {@code search_performed} and
 * {@code page_not_found}. Fields ride the thread context so the production JSON layout writes them as top-level
 * keys. Field names are binding: jakemon's panels query them. Never throws.
 */
public final class ReaderEvents {

    /** Logger name the plane filters on. */
    public static final String LOGGER_NAME = "com.wikantik.events.reader";

    private static final Logger EVENTS = LogManager.getLogger( LOGGER_NAME );
    private static final Logger LOG = LogManager.getLogger( ReaderEvents.class );
    private static final int MAX_QUERY = 200;
    private static final int MAX_PAGE = 200;
    private static final int MAX_PATH = 500;
    private static final int MAX_REFERRER = 500;

    private ReaderEvents() {
    }

    /** Emits one {@code search_performed} event; {@code surface} is {@code spa} or {@code api}. */
    public static void searchPerformed( final String query, final int results, final String surface ) {
        final Map< String, String > fields = new HashMap<>();
        fields.put( "event.action", "search_performed" );
        fields.put( "search.query", cut( normalizeQuery( query ), MAX_QUERY ) );
        fields.put( "search.results", Integer.toString( results ) );
        fields.put( "search.surface", surface == null ? "api" : surface );
        emit( fields, "search performed" );
    }

    /** Emits one {@code page_not_found} event; the referrer key is absent when null or blank. */
    public static void pageNotFound( final String page, final String urlPath, final String referrerOrNull ) {
        final Map< String, String > fields = new HashMap<>();
        fields.put( "event.action", "page_not_found" );
        fields.put( "wiki.page", cut( page == null ? "" : page, MAX_PAGE ) );
        fields.put( "url.path", cut( urlPath == null ? "" : urlPath, MAX_PATH ) );
        if ( referrerOrNull != null && !referrerOrNull.isBlank() ) {
            fields.put( "http.request.referrer", cut( referrerOrNull, MAX_REFERRER ) );
        }
        emit( fields, "page not found" );
    }

    private static void emit( final Map< String, String > fields, final String message ) {
        try ( CloseableThreadContext.Instance ignored = CloseableThreadContext.putAll( fields ) ) {
            EVENTS.info( message );
        } catch ( final RuntimeException e ) {
            LOG.warn( "Could not emit reader event '{}': {}", message, e.getClass().getSimpleName(), e );
        }
    }

    /** Trimmed, with runs of whitespace collapsed to one space. */
    static String normalizeQuery( final String q ) {
        return q == null ? "" : q.trim().replaceAll( "\\s+", " " );
    }

    private static String cut( final String s, final int max ) {
        return s.length() > max ? s.substring( 0, max ) : s;
    }
}
