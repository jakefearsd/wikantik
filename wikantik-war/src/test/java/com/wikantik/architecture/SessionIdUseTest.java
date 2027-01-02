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
package com.wikantik.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The id of a browser session is as good as its cookie: whoever reads it in a log can take the session over. Log lines use
 * {@code SessionTag}, so main code asks a session for its id only where the id itself is needed.
 */
class SessionIdUseTest {

    private static final Pattern ASKS_FOR_THE_ID = Pattern.compile( "[sS]ession(\\([^()]*\\))?\\s*\\.getId\\(\\)" );
    private static final Set< String > NEEDS_IT = Set.of(
            "wikantik-main/src/main/java/com/wikantik/auth/DefaultAuthenticationManager.java", // renumbers the session at login
            "wikantik-main/src/main/java/com/wikantik/auth/SessionMonitor.java",               // finds the wiki's session by it
            "wikantik-main/src/main/java/com/wikantik/auth/SessionTag.java" );

    @Test
    void onlyTheSessionStoreReadsSessionIds() throws IOException {
        final Path root = ConfigSurfaceDriftTest.repoRoot();
        final Set< String > found = new TreeSet<>();
        try ( Stream< Path > modules = Files.list( root ) ) {
            for ( final Path main : modules.map( m -> m.resolve( "src/main/java" ) ).filter( Files::isDirectory ).toList() ) {
                try ( Stream< Path > files = Files.walk( main ) ) {
                    for ( final Path file : files.filter( f -> f.toString().endsWith( ".java" ) ).toList() ) {
                        if ( ASKS_FOR_THE_ID.matcher( Files.readString( file ) ).find() ) {
                            found.add( root.relativize( file ).toString().replace( '\\', '/' ) );
                        }
                    }
                }
            }
        }
        assertEquals( new TreeSet<>( NEEDS_IT ), found, "use SessionTag.of( session ) in a log line" );
    }
}
