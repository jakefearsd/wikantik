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

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Keeps {@code web.xml} and the API catalogue in step: every {@code /api/} and {@code /tools/} url-pattern is the
 * "pattern" of a catalogue endpoint or is listed in {@code exclusions.json}, and every catalogue or exclusion pattern
 * still exists in {@code web.xml}.
 */
class ApiReferenceDriftTest {

    private static final String WEB_XML = "wikantik-war/src/main/webapp/WEB-INF/web.xml";

    @Test
    void web_xml_and_catalogue_agree() throws Exception {
        final Path root = ApiReferenceFiles.repoRoot();
        if ( root == null ) {
            return;   // IDE run without the project root on the cwd chain; CI always has it
        }
        final Set< String > webXml = ApiPatternDrift.allPatterns( root.resolve( WEB_XML ) );
        final Set< String > catalogued = new TreeSet<>();
        for ( final Area area : CatalogueLoader.load( root.resolve( GenerateApiReferenceCli.CATALOGUE_DIR ) ) ) {
            for ( final Endpoint e : area.endpoints() ) {
                catalogued.add( e.pattern() );
            }
        }
        final Set< String > excluded = new TreeSet<>();
        CatalogueLoader.loadExclusions( root.resolve( GenerateApiReferenceCli.EXCLUSIONS_FILE ) )
                .forEach( x -> excluded.add( x.pattern() ) );

        final String report = ApiPatternDrift.report( webXml, catalogued, excluded );

        assertEquals( "", report, "\nweb.xml and the HTTP API catalogue have drifted:\n" + report );
    }

    @Test
    void web_xml_declares_api_patterns() throws Exception {
        final Path root = ApiReferenceFiles.repoRoot();
        if ( root == null ) {
            return;
        }
        final Set< String > api = ApiPatternDrift.apiPatterns( root.resolve( WEB_XML ) );
        assertTrue( api.contains( "/api/search" ), "the parser should see the /api/search mapping, saw " + api );
        assertTrue( api.stream().allMatch( ApiPatternDrift::isApiPattern ) );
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
    void non_api_catalogue_patterns_still_have_to_exist_in_web_xml() {
        final String report = ApiPatternDrift.report( Set.of( "/api/a" ), Set.of( "/api/a", "/wiki/*" ), Set.of() );

        assertTrue( report.contains( "[/wiki/*]" ), report );
    }
}
