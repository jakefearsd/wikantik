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
package com.wikantik.war;

import com.wikantik.boot.WikantikApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A second start on a busy port must end, and must end before an engine opens the data the first one is using. */
class PortInUseTest {

    @Test
    void aTakenPortEndsTheProcessBeforeTheWikiStarts( @TempDir final Path dir ) throws Exception {
        try ( ServerSocket taken = new ServerSocket( 0 ) ) {
            final String output = startOn( taken, dir );
            assertTrue( output.contains( "Port " + taken.getLocalPort() ), output );
            assertFalse( output.contains( "WikiEngine" ), output );
            assertFalse( Files.exists( dir.resolve( "wikantik-files" ) ), "the engine started" );
        }
    }

    /** A start that fails after the engine began stops the engine first, and that ends logging. */
    @Test
    void theReasonIsPrintedEvenWhenLoggingHasEnded( @TempDir final Path dir ) throws Exception {
        final Path silent = Files.writeString( dir.resolve( "silent.xml" ),
                "<Configuration><Loggers><Root level=\"OFF\"/></Loggers></Configuration>" );
        try ( ServerSocket taken = new ServerSocket( 0 ) ) {
            final String output = startOn( taken, dir, "-Dlog4j2.configurationFile=" + silent );
            assertTrue( output.contains( "The wiki did not start: " ) && output.contains( "" + taken.getLocalPort() ), output );
        }
    }

    private static String startOn( final ServerSocket taken, final Path dir, final String... options ) throws Exception {
        final Path log = dir.resolve( "out.log" );
        final List< String > command = new ArrayList<>( List.of(
                Path.of( System.getProperty( "java.home" ), "bin", "java" ).toString(),
                "-cp", System.getProperty( "java.class.path" ), "-Duser.home=" + dir ) );
        command.addAll( List.of( options ) );
        command.addAll( List.of( WikantikApplication.class.getName(), "--server.port=" + taken.getLocalPort(),
                "--server.tomcat.basedir=" + dir ) );
        final Process process = new ProcessBuilder( command )
                .redirectErrorStream( true ).redirectOutput( log.toFile() ).directory( dir.toFile() ).start();
        try {
            assertTrue( process.waitFor( 30, TimeUnit.SECONDS ), () -> "still running" );
        } finally {
            process.destroyForcibly();
        }
        final String output = Files.readString( log, StandardCharsets.UTF_8 );
        assertEquals( 1, process.exitValue(), output );
        return output;
    }
}
