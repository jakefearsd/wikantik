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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Renders {@code docs/wikantik-pages/WikantikHttpApiReference.md} from the catalogue in
 * {@code docs/api-reference/catalogue/*.json}. Mirrors {@code GenerateConfigReferenceCli}: {@code --write} overwrites
 * the page, {@code --check} reports whether the committed page matches (exit 0 in sync, 1 stale, 2 catalogue
 * invalid). Run through {@code bin/api-reference.sh}.
 */
public final class GenerateApiReferenceCli {

    /** Whether to write the page or only compare it. */
    public enum Mode { WRITE, CHECK }

    /** Outcome of a run: a process exit code and a one-line summary. */
    public record Result( int exitCode, String summary ) {}

    private static final Logger LOG = LogManager.getLogger( GenerateApiReferenceCli.class );

    /** The catalogue directory, relative to the repository root. */
    public static final String CATALOGUE_DIR = "docs/api-reference/catalogue";
    /** The exclusions file, relative to the repository root. */
    public static final String EXCLUSIONS_FILE = "docs/api-reference/exclusions.json";
    /** The generated wiki page, relative to the repository root. */
    public static final String PAGE_FILE = "docs/wikantik-pages/WikantikHttpApiReference.md";

    /** The page text the catalogue under {@code repoRoot} produces. */
    public String generate( final Path repoRoot ) throws IOException {
        return ApiReferenceRenderer.render( CatalogueLoader.load( repoRoot.resolve( CATALOGUE_DIR ) ) );
    }

    /** Runs the generator against the repository at {@code repoRoot}. */
    public Result run( final Path repoRoot, final Mode mode ) throws IOException {
        final String page;
        try {
            page = generate( repoRoot );
        } catch ( final CatalogueException e ) {
            LOG.warn( "API catalogue under {} is invalid, no page generated: {}", repoRoot, e.getMessage() );
            return new Result( 2, "catalogue invalid: " + e.getMessage() );
        }
        final Path file = repoRoot.resolve( PAGE_FILE );
        if ( mode == Mode.WRITE ) {
            Files.writeString( file, page, StandardCharsets.UTF_8 );
            return new Result( 0, "wrote " + file );
        }
        if ( matches( file, page ) ) {
            return new Result( 0, "in sync" );
        }
        return new Result( 1, "stale: " + file + " (run bin/api-reference.sh --write to regenerate)" );
    }

    private static boolean matches( final Path file, final String generated ) throws IOException {
        return Files.exists( file )
                && Files.readString( file, StandardCharsets.UTF_8 ).replace( "\r\n", "\n" ).equals( generated );
    }

    public static void main( final String[] args ) throws IOException {
        if ( args.length < 1 ) {
            System.err.println( "Usage: generate-api-reference <repoRoot> [--write|--check]" );
            System.exit( 64 );
        }
        Mode mode = Mode.WRITE;
        for ( int i = 1; i < args.length; i++ ) {
            switch ( args[ i ] ) {
                case "--write" -> mode = Mode.WRITE;
                case "--check" -> mode = Mode.CHECK;
                default -> {
                    System.err.println( "unknown flag: " + args[ i ] );
                    System.exit( 64 );
                }
            }
        }
        final Result result = new GenerateApiReferenceCli().run( Path.of( args[ 0 ] ), mode );
        System.out.println( result.summary() );
        System.exit( result.exitCode() );
    }
}
