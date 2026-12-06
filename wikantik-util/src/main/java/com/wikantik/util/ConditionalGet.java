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

package com.wikantik.util;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import jakarta.servlet.http.HttpServletRequest;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Date;
import java.util.Locale;

/**
 * HTTP conditional-GET support (ETag, If-None-Match, If-Modified-Since) behind
 * {@link HttpUtil#createETag} and {@link HttpUtil#checkFor304}. Exists so HttpUtil keeps only
 * request-level helpers; stateless. Logs under the {@code HttpUtil} logger name.
 */
final class ConditionalGet {

    private static final Logger LOG = LogManager.getLogger( HttpUtil.class );

    private ConditionalGet() {
    }

    /**
     *  Creates an ETag based on page information. An ETag is unique to each page and version, so it can be used to check if the page has
     *  changed. Do not assume that the ETag is in any particular format.
     *  
     *  @param pageName  The page name for which the ETag should be created.
     *  @param lastModified  The page last modified date for which the ETag should be created.
     *  @return A String depiction of an ETag.
     */
    static String createETag( final String pageName, final Date lastModified ) {
        return Long.toString( pageName.hashCode() ^ lastModified.getTime() );
    }
    
    /**
     *  If returns true, then should return a 304 (HTTP_NOT_MODIFIED)
     *
     *  @param req the HTTP request
     *  @param pageName the wiki page name to check for
     *  @param lastModified the last modified date of the wiki page to check for
     *  @return the result of the check
     */
    static boolean checkFor304( final HttpServletRequest req, final String pageName, final Date lastModified ) {
        // We'll do some handling for CONDITIONAL GET (and return a 304). If the client has set the following headers, do not try
        // for a 304 — they want specifically a fresh copy.
        //    pragma: no-cache
        //    cache-control: no-cache
        if( "no-cache".equalsIgnoreCase( req.getHeader( "Pragma" ) )
            || "no-cache".equalsIgnoreCase( req.getHeader( "cache-control" ) ) ) {
            return false;
        }

        //  HTTP 1.1 ETags go first
        if( matchesETag( req, pageName, lastModified ) ) {
            return true;
        }

        //  Next, try if-modified-since
        return matchesIfModifiedSince( req, lastModified );
    }

    private static boolean matchesETag( final HttpServletRequest req, final String pageName, final Date lastModified ) {
        final String thisTag = createETag( pageName, lastModified );
        final String eTag = req.getHeader( "If-None-Match" );
        return eTag != null && eTag.equals( thisTag );
    }

    private static boolean matchesIfModifiedSince( final HttpServletRequest req, final Date lastModified ) {
        final long ifModifiedSince;
        try {
            ifModifiedSince = req.getDateHeader( "If-Modified-Since" );
        } catch( final IllegalArgumentException e ) {
            LOG.debug( "Ignoring malformed If-Modified-Since header: {}", e.getMessage() );
            // Illegal date/time header format.  We fail quietly, and return false.
            return false;
        }

        if( ifModifiedSince != -1 ) {
            return lastModified.getTime() <= ifModifiedSince;
        }

        // Use thread-safe DateTimeFormatter instead of SimpleDateFormat
        final DateTimeFormatter rfcDateFormat = DateTimeFormatter.ofPattern( "EEE, dd MMM yyyy HH:mm:ss z", Locale.US );
        return matchesIfModifiedSinceHeader( req, lastModified, rfcDateFormat );
    }

    private static boolean matchesIfModifiedSinceHeader( final HttpServletRequest req, final Date lastModified,
                                                           final DateTimeFormatter rfcDateFormat ) {
        final String ifModifiedSinceHeader = req.getHeader( "If-Modified-Since" );
        if( ifModifiedSinceHeader == null ) {
            return false;
        }
        try {
            final ZonedDateTime ifModifiedSinceDateTime = ZonedDateTime.parse( ifModifiedSinceHeader, rfcDateFormat );
            final Date ifModifiedSinceDate = Date.from( ifModifiedSinceDateTime.toInstant() );
            return lastModified.before( ifModifiedSinceDate );
        } catch( final DateTimeParseException e ) {
            LOG.warn( e.getLocalizedMessage(), e );
            return false;
        }
    }

}
