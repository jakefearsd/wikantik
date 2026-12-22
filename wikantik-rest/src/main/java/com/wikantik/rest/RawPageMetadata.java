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

import com.wikantik.api.core.Page;
import com.wikantik.api.frontmatter.ParsedPage;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;

/**
 * Derives the fields of the raw-content representation ({@code ?format=md|json}) of a page from its parsed
 * frontmatter and body: title, summary, tags, created date and the leading-heading strip. Pure functions of their
 * inputs, split out of {@link WikiPageFormatFilter} so the filter carries only request handling. Logs under the
 * filter's logger name so existing log greps keep working.
 */
final class RawPageMetadata {

    private static final Logger LOG = LogManager.getLogger( WikiPageFormatFilter.class );

    private static final int SUMMARY_MAX_CHARS = 300;

    private RawPageMetadata() {
    }

    static String extractTitle( final Page page, final ParsedPage parsed ) {
        final Object t = parsed.metadata().get( "title" );
        if ( t != null && !t.toString().isBlank() ) {
            return t.toString();
        }
        return page.getName();
    }

    /** The {@code summary}, else {@code description} frontmatter, else the body's first paragraph (headings skipped), cut to 300 characters. */
    static String extractSummary( final ParsedPage parsed ) {
        final Object summary = parsed.metadata().get( "summary" );
        if ( summary != null && !summary.toString().isBlank() ) {
            return truncate( summary.toString(), SUMMARY_MAX_CHARS );
        }
        final Object description = parsed.metadata().get( "description" );
        if ( description != null && !description.toString().isBlank() ) {
            return truncate( description.toString(), SUMMARY_MAX_CHARS );
        }
        final String body = parsed.body() == null ? "" : parsed.body();
        final StringBuilder firstPara = new StringBuilder();
        for ( final String line : body.split( "\r?\n" ) ) {
            final String stripped = line.trim();
            if ( stripped.isEmpty() ) {
                if ( firstPara.length() > 0 ) {
                    break;
                }
                continue;
            }
            if ( stripped.startsWith( "#" ) ) {
                continue;
            }
            if ( firstPara.length() > 0 ) {
                firstPara.append( ' ' );
            }
            firstPara.append( stripped );
        }
        return truncate( firstPara.toString(), SUMMARY_MAX_CHARS );
    }

    private static String truncate( final String s, final int max ) {
        if ( s.length() <= max ) {
            return s;
        }
        return s.substring( 0, max - 1 ) + "\u2026";
    }

    static List< String > extractTags( final Map< String, Object > meta ) {
        final Object tags = meta.get( "tags" );
        if ( tags == null ) {
            return List.of();
        }
        if ( tags instanceof List< ? > list ) {
            final List< String > out = new ArrayList<>( list.size() );
            for ( final Object o : list ) {
                if ( o != null ) {
                    out.add( o.toString().trim() );
                }
            }
            return out;
        }
        final String csv = tags.toString();
        if ( csv.isBlank() ) {
            return List.of();
        }
        final List< String > out = new ArrayList<>();
        for ( final String p : csv.split( "," ) ) {
            final String trimmed = p.trim();
            if ( !trimmed.isEmpty() ) {
                out.add( trimmed );
            }
        }
        return out;
    }

    static Date extractCreated( final Map< String, Object > meta, final Page page ) {
        final Object created = meta.get( "created" );
        if ( created instanceof Date d ) {
            return d;
        }
        if ( created != null && !created.toString().isBlank() ) {
            try {
                final LocalDate ld = LocalDate.parse( created.toString() );
                return Date.from( ld.atStartOfDay( ZoneOffset.UTC ).toInstant() );
            } catch ( final DateTimeParseException ex ) {
                LOG.warn( "WikiPageFormatFilter: unparseable 'created' frontmatter '{}': {}",
                        created, ex.getMessage() );
            }
        }
        final Object date = meta.get( "date" );
        if ( date instanceof Date d ) {
            return d;
        }
        return page.getLastModified();
    }

    /** {@code body} without its first line when that is a {@code # } heading equal to {@code title}; otherwise unchanged. */
    static String stripLeadingH1( final String body, final String title ) {
        final String trimmed = body.stripLeading();
        if ( !trimmed.startsWith( "# " ) ) {
            return body;
        }
        final int nl = trimmed.indexOf( '\n' );
        final String firstLine = ( nl < 0 ? trimmed : trimmed.substring( 0, nl ) ).substring( 2 ).trim();
        if ( !firstLine.equals( title ) ) {
            return body;
        }
        if ( nl < 0 ) {
            return "";
        }
        return trimmed.substring( nl + 1 ).stripLeading();
    }
}
