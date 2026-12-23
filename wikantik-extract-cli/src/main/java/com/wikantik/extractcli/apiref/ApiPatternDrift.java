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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;

/**
 * Compares the HTTP URL patterns the container serves, as recorded in the surface inventory, with the patterns the API
 * catalogue covers, so a new {@code /api/} or {@code /tools/} mapping cannot ship undocumented and a catalogue entry
 * cannot outlive its mapping. {@code ContainerSurfaceTest} in wikantik-war keeps the inventory true to what the
 * container is told to run.
 */
public final class ApiPatternDrift {

    private static final String[] API_PREFIXES = { "/api/", "/tools/" };

    /** The surface inventory, relative to the repository root. */
    public static final String INVENTORY = "wikantik-war/src/main/surface/container-surface.json";

    private ApiPatternDrift() {}

    /**
     * Every url-pattern in the inventory (servlet and filter mappings alike) that starts with {@code /api/} or
     * {@code /tools/}.
     */
    public static Set< String > apiPatterns( final Path inventory ) throws IOException {
        final Set< String > api = new TreeSet<>();
        for ( final String pattern : allPatterns( inventory ) ) {
            if ( isApiPattern( pattern ) ) {
                api.add( pattern );
            }
        }
        return api;
    }

    /** Every url-pattern of every filter and servlet in the inventory, whatever it maps. */
    public static Set< String > allPatterns( final Path inventory ) throws IOException {
        try ( Reader reader = Files.newBufferedReader( inventory, StandardCharsets.UTF_8 ) ) {
            final JsonObject root = JsonParser.parseReader( reader ).getAsJsonObject();
            final Set< String > patterns = new TreeSet<>();
            for ( final String section : new String[] { "filters", "servlets" } ) {
                if ( !root.has( section ) ) {
                    throw new IOException( inventory + ": cannot read the surface inventory: no \"" + section + "\" array" );
                }
                for ( final JsonElement declaration : root.getAsJsonArray( section ) ) {
                    declaration.getAsJsonObject().getAsJsonArray( "patterns" ).forEach( p -> patterns.add( p.getAsString() ) );
                }
            }
            return patterns;
        } catch ( final JsonParseException | IllegalStateException e ) {
            throw new IOException( inventory + ": cannot read the surface inventory: " + e.getMessage(), e );
        }
    }

    /** True for a pattern the API reference is responsible for. */
    public static boolean isApiPattern( final String pattern ) {
        for ( final String prefix : API_PREFIXES ) {
            if ( pattern.startsWith( prefix ) ) {
                return true;
            }
        }
        return false;
    }

    /**
     * The drift between the inventory and the catalogue, as a message that says which file to edit; empty when there
     * is none.
     *
     * @param declaredPatterns  every url-pattern in the inventory
     * @param catalogued        the {@code pattern} of every catalogue endpoint
     * @param excluded          the {@code pattern} of every exclusions.json entry
     */
    public static String report( final Set< String > declaredPatterns, final Set< String > catalogued,
                                 final Set< String > excluded ) {
        final Set< String > uncovered = new TreeSet<>();
        for ( final String pattern : declaredPatterns ) {
            if ( isApiPattern( pattern ) && !catalogued.contains( pattern ) && !excluded.contains( pattern ) ) {
                uncovered.add( pattern );
            }
        }
        final Set< String > staleCatalogue = missingFrom( catalogued, declaredPatterns );
        final Set< String > staleExclusions = missingFrom( excluded, declaredPatterns );
        final StringBuilder out = new StringBuilder();
        if ( !uncovered.isEmpty() ) {
            out.append( INVENTORY + " url-patterns with no catalogue entry and no exclusion: " ).append( uncovered )
                    .append( ". Add an endpoint with that \"pattern\" to a file in docs/api-reference/catalogue/,"
                            + " or list the pattern with a reason in docs/api-reference/exclusions.json.\n" );
        }
        if ( !staleCatalogue.isEmpty() ) {
            out.append( "catalogue \"pattern\" values that are not in " + INVENTORY + ": " ).append( staleCatalogue )
                    .append( ". Fix or remove those endpoints in docs/api-reference/catalogue/*.json.\n" );
        }
        if ( !staleExclusions.isEmpty() ) {
            out.append( "exclusions that are not in " + INVENTORY + ": " ).append( staleExclusions )
                    .append( ". Remove them from docs/api-reference/exclusions.json.\n" );
        }
        return out.toString();
    }

    private static Set< String > missingFrom( final Set< String > candidates, final Set< String > declaredPatterns ) {
        final Set< String > missing = new TreeSet<>( candidates );
        missing.removeAll( declaredPatterns );
        return missing;
    }
}
