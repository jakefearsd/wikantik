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

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class YouTubeVideoTest {

    private static final String ID = "dQw4w9WgXcQ";

    @Test
    void idFromUrlAcceptsEveryYouTubeShape() {
        for( final String url : new String[] {
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                "http://youtube.com/watch?feature=share&v=dQw4w9WgXcQ&t=42",
                "https://m.youtube.com/watch?v=dQw4w9WgXcQ",
                "https://youtu.be/dQw4w9WgXcQ?si=x",
                "https://www.youtube.com/shorts/dQw4w9WgXcQ",
                "https://www.youtube.com/embed/dQw4w9WgXcQ",
                "https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ" } ) {
            assertEquals( Optional.of( ID ), YouTubeVideo.idFromUrl( url ), url );
        }
    }

    @Test
    void idFromUrlRefusesOtherUrls() {
        for( final String url : new String[] {
                "https://youtube.com.evil.example/watch?v=dQw4w9WgXcQ",
                "https://vimeo.com/123",
                "javascript:alert(1)",
                "https://www.youtube.com/watch?v=short",
                "https://www.youtube.com/playlist?list=PL123",
                "not a url at all" } ) {
            assertTrue( YouTubeVideo.idFromUrl( url ).isEmpty(), url );
        }
    }

    @Test
    void fromParamsAcceptsIdStartAndUploaded() {
        final YouTubeVideo v = YouTubeVideo.fromParams( Map.of( "id", ID, "title", "Intro", "start", "90", "uploaded", "2026-11-30" ) );
        assertEquals( ID, v.id() );
        assertEquals( "Intro", v.title() );
        assertEquals( 90, v.start() );
        assertEquals( LocalDate.of( 2026, 11, 30 ), v.uploaded() );
        assertEquals( "https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=90s", v.watchUrl() );
        assertEquals( "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", v.thumbnailUrl() );
        assertEquals( "https://www.youtube.com/embed/dQw4w9WgXcQ", v.embedUrl() );
    }

    @Test
    void watchUrlHasNoTimeWhenStartIsZero() {
        final YouTubeVideo v = YouTubeVideo.fromParams( Map.of( "url", "https://youtu.be/dQw4w9WgXcQ", "title", "T" ) );
        assertEquals( "https://www.youtube.com/watch?v=dQw4w9WgXcQ", v.watchUrl() );
        assertEquals( 0, v.start() );
        assertNull( v.uploaded() );
    }

    @Test
    void fromParamsRefusesBadInput() {
        final String[][] bad = {
                { "title", "T" },
                { "id", "short", "title", "T" },
                { "url", "https://vimeo.com/1", "title", "T" },
                { "id", ID },
                { "id", ID, "title", "  " },
                { "id", ID, "title", "T", "start", "-1" },
                { "id", ID, "title", "T", "start", "1m" },
                { "id", ID, "title", "T", "uploaded", "2026-13-01" },
                { "id", ID, "url", "https://youtu.be/AAAAAAAAAAA", "title", "T" } };
        for( final String[] kv : bad ) {
            final java.util.HashMap<String,String> m = new java.util.HashMap<>();
            for( int i = 0; i < kv.length; i += 2 ) {
                m.put( kv[ i ], kv[ i + 1 ] );
            }
            assertThrows( IllegalArgumentException.class, () -> YouTubeVideo.fromParams( m ), m.toString() );
        }
    }

    @Test
    void errorMessageNamesTheParam() {
        final IllegalArgumentException e = assertThrows( IllegalArgumentException.class,
                () -> YouTubeVideo.fromParams( Map.of( "id", ID, "title", "T", "start", "1m" ) ) );
        assertTrue( e.getMessage().contains( "start" ) );
    }

    @Test
    void urlStartIsUsedWhenThereIsNoStartParam() {
        assertEquals( 90, YouTubeVideo.fromParams( Map.of( "url", "https://youtu.be/dQw4w9WgXcQ?t=90", "title", "T" ) ).start() );
        assertEquals( 90, YouTubeVideo.fromParams( Map.of( "url", "https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=90s", "title", "T" ) ).start() );
    }

    @Test
    void startParamBeatsUrlStartAndOverlongUrlStartIsIgnored() {
        assertEquals( 5, YouTubeVideo.fromParams( Map.of( "url", "https://youtu.be/dQw4w9WgXcQ?t=90", "title", "T", "start", "5" ) ).start() );
        assertEquals( 0, YouTubeVideo.fromParams( Map.of( "url", "https://youtu.be/dQw4w9WgXcQ?t=1234567890", "title", "T" ) ).start() );
        assertEquals( 0, YouTubeVideo.fromParams( Map.of( "url", "https://youtu.be/dQw4w9WgXcQ?t=1m30s", "title", "T" ) ).start() );
    }

    @Test
    void plainWatchUrlNeverCarriesStart() {
        final YouTubeVideo v = YouTubeVideo.fromParams( Map.of( "id", ID, "title", "T", "start", "90" ) );
        assertEquals( "https://www.youtube.com/watch?v=dQw4w9WgXcQ", v.plainWatchUrl() );
    }
}
