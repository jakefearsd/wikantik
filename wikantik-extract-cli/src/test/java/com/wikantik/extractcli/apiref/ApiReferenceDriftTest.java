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

import com.wikantik.extractcli.apiref.CatalogueModel.Area;
import com.wikantik.extractcli.apiref.CatalogueModel.Endpoint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Keeps the container surface inventory and the API catalogue in step: every {@code /api/} and {@code /tools/}
 * url-pattern is the "pattern" of a catalogue endpoint or is listed in {@code exclusions.json}, and every catalogue or
 * exclusion pattern still exists in the inventory.
 */
class ApiReferenceDriftTest {

    @Test
    void inventory_and_catalogue_agree() throws Exception {
        final Path root = ApiReferenceFiles.repoRoot();
        if ( root == null ) {
            return;   // IDE run without the project root on the cwd chain; CI always has it
        }
        final Set< String > declared = ApiPatternDrift.allPatterns( root.resolve( ApiPatternDrift.INVENTORY ) );
        final Set< String > catalogued = new TreeSet<>();
        for ( final Area area : CatalogueLoader.load( root.resolve( GenerateApiReferenceCli.CATALOGUE_DIR ) ) ) {
            for ( final Endpoint e : area.endpoints() ) {
                catalogued.add( e.pattern() );
            }
        }
        final Set< String > excluded = new TreeSet<>();
        CatalogueLoader.loadExclusions( root.resolve( GenerateApiReferenceCli.EXCLUSIONS_FILE ) )
                .forEach( x -> excluded.add( x.pattern() ) );

        final String report = ApiPatternDrift.report( declared, catalogued, excluded );

        assertEquals( "", report, "\n" + ApiPatternDrift.INVENTORY + " and the HTTP API catalogue have drifted:\n" + report );
    }

    @Test
    void inventory_declares_api_patterns() throws Exception {
        final Path root = ApiReferenceFiles.repoRoot();
        if ( root == null ) {
            return;
        }
        final Set< String > api = ApiPatternDrift.apiPatterns( root.resolve( ApiPatternDrift.INVENTORY ) );
        assertTrue( api.contains( "/api/search" ), "the parser should see the /api/search mapping, saw " + api );
        assertTrue( api.stream().allMatch( ApiPatternDrift::isApiPattern ) );
    }

    @Test
    void patterns_come_from_the_filters_and_servlets_of_the_inventory( @TempDir final Path dir ) throws Exception {
        final Path json = Files.writeString( dir.resolve( "surface.json" ), """
                {"filters": [{"patterns": ["/*", "/api/f"]}],
                 "servlets": [{"patterns": ["/api/s", "/wiki/*"]}],
                 "errorPages": [{"code": 404, "location": "/api-error"}]}
                """ );

        assertEquals( Set.of( "/*", "/api/f", "/api/s", "/wiki/*" ), ApiPatternDrift.allPatterns( json ) );
        assertEquals( Set.of( "/api/f", "/api/s" ), ApiPatternDrift.apiPatterns( json ) );
    }

    @Test
    void an_inventory_without_servlets_is_refused_by_name( @TempDir final Path dir ) throws Exception {
        final Path json = Files.writeString( dir.resolve( "surface.json" ), "{\"filters\": []}" );

        final IOException refused = assertThrows( IOException.class, () -> ApiPatternDrift.allPatterns( json ) );

        assertTrue( refused.getMessage().contains( "surface.json" ), refused.getMessage() );
    }

    @Test
    void report_names_the_inventory_file() {
        final String report = ApiPatternDrift.report( Set.of( "/api/new" ), Set.of( "/api/gone" ), Set.of( "/api/old" ) );

        assertEquals( 3, report.lines().filter( l -> l.contains( "wikantik-war/src/main/surface/container-surface.json" ) ).count(),
                report );
        assertTrue( !report.contains( "web.xml" ), report );
    }

    @Test
    void report_is_empty_when_everything_is_covered() {
        assertEquals( "", ApiPatternDrift.report( Set.of( "/api/a", "/api/b/*", "/wiki/*", "/tools/*" ),
                Set.of( "/api/a", "/tools/*" ), Set.of( "/api/b/*" ) ) );
    }

    @Test
    void report_lists_uncovered_patterns_and_says_where_to_add_them() {
        final String report = ApiPatternDrift.report( Set.of( "/api/a", "/api/new", "/other" ), Set.of( "/api/a" ), Set.of() );

        assertTrue( report.contains( "[/api/new]" ), report );
        assertTrue( !report.contains( "/other" ), report );
        assertTrue( report.contains( "docs/api-reference/catalogue/" ) && report.contains( "exclusions.json" ), report );
    }

    @Test
    void report_lists_stale_catalogue_and_exclusion_patterns() {
        final String report = ApiPatternDrift.report( Set.of( "/api/a" ), Set.of( "/api/a", "/api/gone" ),
                Set.of( "/api/old/*" ) );

        assertTrue( report.contains( "[/api/gone]" ) && report.contains( "catalogue/*.json" ), report );
        assertTrue( report.contains( "[/api/old/*]" ) && report.contains( "exclusions.json" ), report );
    }

    @Test
    void non_api_catalogue_patterns_still_have_to_exist_in_the_inventory() {
        final String report = ApiPatternDrift.report( Set.of( "/api/a" ), Set.of( "/api/a", "/wiki/*" ), Set.of() );

        assertTrue( report.contains( "[/wiki/*]" ), report );
    }
}
