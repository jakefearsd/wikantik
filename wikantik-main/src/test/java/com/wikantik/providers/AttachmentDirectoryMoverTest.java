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
package com.wikantik.providers;

import com.wikantik.api.exceptions.ProviderException;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AttachmentDirectoryMoverTest {

    @TempDir
    Path tmp;

    @Test
    void failedSourceDeleteKeepsEveryFileSomewhere() throws IOException {
        final Path src = tmp.resolve( "src" );
        final Path locked = src.resolve( "locked" );
        Files.createDirectories( locked );
        Files.writeString( locked.resolve( "stuck.txt" ), "stuck" );
        for( int i = 0; i < 30; i++ ) {
            Files.writeString( src.resolve( "f" + i + ".txt" ), "content" + i );
        }
        // A read-only directory: its file cannot be deleted, so the source delete fails part-way.
        Assumptions.assumeTrue( locked.toFile().setWritable( false ) );
        Assumptions.assumeFalse( Files.isWritable( locked ), "running as a user that ignores directory permissions" );
        // Destination parent is missing, so renameTo fails and the copy+delete fallback runs.
        final Path dest = tmp.resolve( "missing-parent" ).resolve( "dest" );
        try {
            assertThrows( ProviderException.class,
                    () -> AttachmentDirectoryMover.move( src.toFile(), dest.toFile(), "Old", "New" ) );
            for( int i = 0; i < 30; i++ ) {
                final String name = "f" + i + ".txt";
                assertTrue( Files.exists( src.resolve( name ) ) || Files.exists( dest.resolve( name ) ),
                        name + " is present in neither the source nor the destination" );
            }
            assertEquals( "stuck", Files.readString( dest.resolve( "locked" ).resolve( "stuck.txt" ) ) );
        } finally {
            locked.toFile().setWritable( true );
        }
    }
}
