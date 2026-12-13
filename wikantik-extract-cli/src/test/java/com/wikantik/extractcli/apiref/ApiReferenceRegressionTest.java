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
package com.wikantik.extractcli.apiref;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfEnvironmentVariable;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The committed {@code docs/wikantik-pages/WikantikHttpApiReference.md} must equal what the generator produces from
 * the committed catalogue. Regenerate with {@code bin/api-reference.sh --write}.
 */
@DisabledIfEnvironmentVariable( named = "WIKANTIK_SKIP_MAIN_REGRESSION", matches = "1" )
class ApiReferenceRegressionTest {

    @Test
    void committed_page_matches_generated_output() throws Exception {
        final Path root = ApiReferenceFiles.repoRoot();
        if ( root == null ) {
            return;   // IDE run without the project root on the cwd chain; CI always has it
        }
        final GenerateApiReferenceCli.Result r = new GenerateApiReferenceCli().run( root, GenerateApiReferenceCli.Mode.CHECK );
        assertEquals( 0, r.exitCode(), "HTTP API reference is stale or the catalogue is invalid: " + r.summary()
                + " (edit docs/api-reference/catalogue/*.json, then run bin/api-reference.sh --write)" );
    }

    @Test
    void committed_page_is_a_wiki_page_with_the_expected_identity() throws Exception {
        final Path root = ApiReferenceFiles.repoRoot();
        if ( root == null ) {
            return;
        }
        final String page = Files.readString( root.resolve( GenerateApiReferenceCli.PAGE_FILE ) );
        assertTrue( page.contains( "canonical_id: " + ApiReferenceRenderer.CANONICAL_ID + "\n" ) );
    }

    @Test
    void an_invalid_catalogue_is_exit_2_and_writes_no_page( @org.junit.jupiter.api.io.TempDir final Path root ) throws Exception {
        final Path dir = java.nio.file.Files.createDirectories( root.resolve( GenerateApiReferenceCli.CATALOGUE_DIR ) );
        java.nio.file.Files.writeString( dir.resolve( "bad.json" ), "{ \"area\": \"A\" }" );

        final GenerateApiReferenceCli.Result r = new GenerateApiReferenceCli().run( root, GenerateApiReferenceCli.Mode.WRITE );

        assertEquals( 2, r.exitCode(), r.summary() );
        org.junit.jupiter.api.Assertions.assertTrue( r.summary().startsWith( "catalogue invalid: " ), r.summary() );
        org.junit.jupiter.api.Assertions.assertFalse(
                java.nio.file.Files.exists( root.resolve( GenerateApiReferenceCli.PAGE_FILE ) ), "no page may be written" );
    }
}
