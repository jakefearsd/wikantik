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
package com.wikantik.search;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pins {@link LuceneProviderSettings#prepareDirectory}: an unusable directory is logged, never thrown. */
class LuceneProviderSettingsDirectoryTest {

    @TempDir
    Path tmp;

    @Test
    void regularFileInPlaceOfDirectoryIsLoggedAndInitializationContinues() throws IOException {
        final Path file = tmp.resolve( "not-a-dir" );
        Files.writeString( file, "x", StandardCharsets.UTF_8 );

        assertDoesNotThrow( () -> LuceneProviderSettings.prepareDirectory( file.toFile() ) );

        assertTrue( Files.isRegularFile( file ), "the file must be left untouched" );
        assertEquals( "x", Files.readString( file, StandardCharsets.UTF_8 ) );
    }

    @Test
    void uncreatableDirectoryUnderAFileIsLoggedAndInitializationContinues() throws IOException {
        final Path file = tmp.resolve( "blocker" );
        Files.writeString( file, "x", StandardCharsets.UTF_8 );
        final File impossible = new File( file.toFile(), "lucene" );

        assertDoesNotThrow( () -> LuceneProviderSettings.prepareDirectory( impossible ) );

        assertFalse( impossible.exists() );
    }

    @Test
    void missingDirectoryIsCreated() {
        final File dir = tmp.resolve( "a/b/lucene" ).toFile();
        LuceneProviderSettings.prepareDirectory( dir );
        assertTrue( dir.isDirectory() );
    }
}
