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
package com.wikantik.plugin;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A validated YouTube video reference: the value behind the {@code YouTube} plugin call.
 *
 * @param id       the 11-character video id
 * @param title    the human title (required)
 * @param start    start offset in whole seconds, 0 when absent
 * @param uploaded the upload date, or {@code null} when absent
 */
public record YouTubeVideo( String id, String title, int start, LocalDate uploaded ) {

    private static final Logger LOG = LogManager.getLogger( YouTubeVideo.class );
    private static final Pattern ID_PATTERN = Pattern.compile( "[A-Za-z0-9_-]{11}" );
    private static final Pattern START_PATTERN = Pattern.compile( "\\d{1,9}" );
    private static final Pattern URL_START_PATTERN = Pattern.compile( "(\\d{1,9})s?" );
    private static final Set< String > HOSTS = Set.of( "youtube.com", "www.youtube.com", "m.youtube.com",
            "youtu.be", "www.youtube-nocookie.com", "youtube-nocookie.com" );

    /** Builds a video from plugin parameters.
     *  @throws IllegalArgumentException with a message naming the bad parameter */
    public static YouTubeVideo fromParams( final Map< String, String > params ) {
        final String id = resolveId( blankToNull( params.get( "id" ) ), blankToNull( params.get( "url" ) ) );
        final String title = blankToNull( params.get( "title" ) );
        if( title == null ) {
            throw new IllegalArgumentException( "Parameter 'title' is required" );
        }
        final String startParam = blankToNull( params.get( "start" ) );
        final int start = startParam != null ? parseStart( startParam ) : startFromUrl( blankToNull( params.get( "url" ) ) );
        return new YouTubeVideo( id, title.strip(), start,
                parseUploaded( blankToNull( params.get( "uploaded" ) ) ) );
    }

    private static String resolveId( final String id, final String url ) {
        if( id == null && url == null ) {
            throw new IllegalArgumentException( "Parameter 'id' or 'url' is required" );
        }
        if( id != null && !ID_PATTERN.matcher( id ).matches() ) {
            throw new IllegalArgumentException( "Parameter 'id' must be 11 characters of A-Z a-z 0-9 _ -" );
        }
        final String fromUrl = url == null ? null
                : idFromUrl( url ).orElseThrow( () -> new IllegalArgumentException( "Parameter 'url' is not a YouTube video address" ) );
        if( id != null && fromUrl != null && !id.equals( fromUrl ) ) {
            throw new IllegalArgumentException( "Parameters 'id' and 'url' name different videos" );
        }
        return id != null ? id : fromUrl;
    }

    private static int parseStart( final String start ) {
        if( start == null ) {
            return 0;
        }
        if( !START_PATTERN.matcher( start ).matches() ) {
            throw new IllegalArgumentException( "Parameter 'start' must be whole seconds, 0 or more" );
        }
        return Integer.parseInt( start );
    }

    /** The {@code t=} of a YouTube address ({@code 90} or {@code 90s}) as seconds; 0 when absent or not 1-9 digits. */
    private static int startFromUrl( final String url ) {
        if( url == null ) {
            return 0;
        }
        try {
            final String t = queryParam( new URI( url.strip() ).getRawQuery(), "t" );
            if( t != null ) {
                final Matcher m = URL_START_PATTERN.matcher( t );
                if( m.matches() ) {
                    return Integer.parseInt( m.group( 1 ) );
                }
            }
        } catch( final URISyntaxException e ) {
            LOG.warn( "Not a URI, no start taken from it: '{}': {}", url, e.getMessage() );
        }
        return 0;
    }

    private static LocalDate parseUploaded( final String uploaded ) {
        if( uploaded == null ) {
            return null;
        }
        try {
            return LocalDate.parse( uploaded );
        } catch( final DateTimeParseException e ) {
            LOG.warn( "Rejected YouTube 'uploaded' value '{}': {}", uploaded, e.getMessage() );
            throw new IllegalArgumentException( "Parameter 'uploaded' must be a date as YYYY-MM-DD" );
        }
    }

    /** Extracts the video id from a YouTube watch, short, embed or youtu.be address. */
    public static Optional< String > idFromUrl( final String url ) {
        final URI uri;
        try {
            uri = new URI( url.strip() );
        } catch( final URISyntaxException e ) {
            LOG.warn( "Not a URI: '{}': {}", url, e.getMessage() );
            return Optional.empty();
        }
        if( !isYouTubeHost( uri ) ) {
            return Optional.empty();
        }
        final String candidate = candidateId( uri );
        return candidate != null && ID_PATTERN.matcher( candidate ).matches() ? Optional.of( candidate ) : Optional.empty();
    }

    private static boolean isYouTubeHost( final URI uri ) {
        final String scheme = uri.getScheme();
        final String host = uri.getHost();
        return host != null && scheme != null
                && ( scheme.equalsIgnoreCase( "http" ) || scheme.equalsIgnoreCase( "https" ) )
                && HOSTS.contains( host.toLowerCase( Locale.ROOT ) );
    }

    private static String candidateId( final URI uri ) {
        final String path = uri.getPath() == null ? "" : uri.getPath();
        if( uri.getHost().equalsIgnoreCase( "youtu.be" ) ) {
            return path.startsWith( "/" ) ? path.substring( 1 ) : path;
        }
        for( final String prefix : new String[] { "/shorts/", "/embed/" } ) {
            if( path.startsWith( prefix ) ) {
                return path.substring( prefix.length() );
            }
        }
        return path.equals( "/watch" ) ? queryParam( uri.getRawQuery(), "v" ) : null;
    }

    private static String queryParam( final String query, final String name ) {
        if( query == null ) {
            return null;
        }
        for( final String pair : query.split( "&" ) ) {
            if( pair.startsWith( name + "=" ) ) {
                return pair.substring( name.length() + 1 );
            }
        }
        return null;
    }

    private static String blankToNull( final String s ) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    /** The YouTube watch address, with a start offset when one is set. */
    public String watchUrl() {
        return plainWatchUrl() + ( start > 0 ? "&t=" + start + "s" : "" );
    }

    /** The watch address without a start offset, for structured data. */
    public String plainWatchUrl() {
        return "https://www.youtube.com/watch?v=" + id;
    }

    /** The thumbnail image address. */
    public String thumbnailUrl() {
        return "https://i.ytimg.com/vi/" + id + "/hqdefault.jpg";
    }

    /** The embed address, for JSON-LD. */
    public String embedUrl() {
        return "https://www.youtube.com/embed/" + id;
    }
}
