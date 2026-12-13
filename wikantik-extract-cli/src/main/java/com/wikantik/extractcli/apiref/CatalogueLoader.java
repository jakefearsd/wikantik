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
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.wikantik.extractcli.apiref.CatalogueModel.Area;
import com.wikantik.extractcli.apiref.CatalogueModel.Endpoint;
import com.wikantik.extractcli.apiref.CatalogueModel.ErrorRow;
import com.wikantik.extractcli.apiref.CatalogueModel.Example;
import com.wikantik.extractcli.apiref.CatalogueModel.Exclusion;
import com.wikantik.extractcli.apiref.CatalogueModel.Param;
import com.wikantik.extractcli.apiref.CatalogueModel.ResponseField;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Reads and validates the HTTP API catalogue: {@code docs/api-reference/catalogue/*.json} (one file per area) and
 * {@code docs/api-reference/exclusions.json}. Anything that does not match the schema is a {@link CatalogueException}
 * that names the file and the entry, so the catalogue author sees what to fix without reading this class.
 */
public final class CatalogueLoader {

    static final Set< String > METHODS = Set.of( "GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS" );
    static final Set< String > AUTHS = Set.of( "anonymous", "session", "admin", "api-key" );
    static final Set< String > RATE_TIERS = Set.of( "standard", "expensive", "exempt", "none" );
    static final Set< String > PARAM_LOCATIONS = Set.of( "query", "path", "body", "header" );

    private static final Set< String > AREA_KEYS = Set.of( "area", "order", "intro", "endpoints" );
    private static final Set< String > ENDPOINT_KEYS = Set.of( "method", "path", "pattern", "summary", "auth", "authNote",
            "rateTier", "params", "response", "errors", "example", "source" );
    private static final Set< String > PARAM_KEYS = Set.of( "name", "in", "required", "default", "description" );
    private static final Set< String > RESPONSE_KEYS = Set.of( "field", "type", "description" );
    private static final Set< String > ERROR_KEYS = Set.of( "status", "when" );
    private static final Set< String > EXAMPLE_KEYS = Set.of( "request", "response" );
    private static final Set< String > EXCLUSION_KEYS = Set.of( "pattern", "reason" );

    private CatalogueLoader() {}

    /**
     * Loads every {@code *.json} file in {@code catalogueDir}, validates each, and returns the areas in render order
     * (ascending {@code order}, then area name). A method+path pair may appear only once across all files.
     */
    public static List< Area > load( final Path catalogueDir ) throws IOException {
        if ( !Files.isDirectory( catalogueDir ) ) {
            throw new CatalogueException( catalogueDir + ": catalogue directory does not exist" );
        }
        final List< Path > files;
        try ( Stream< Path > listing = Files.list( catalogueDir ) ) {
            files = listing.filter( f -> f.getFileName().toString().endsWith( ".json" ) )
                    .sorted( Comparator.comparing( f -> f.getFileName().toString() ) ).toList();
        }
        if ( files.isEmpty() ) {
            throw new CatalogueException( catalogueDir + ": no *.json catalogue files found" );
        }
        final List< Area > areas = new ArrayList<>();
        final Map< String, String > seen = new HashMap<>();
        for ( final Path file : files ) {
            final Area area = loadArea( file );
            rejectDuplicates( area, seen );
            areas.add( area );
        }
        areas.sort( Comparator.comparingInt( Area::order ).thenComparing( Area::area ) );
        return List.copyOf( areas );
    }

    /** Loads {@code exclusions.json}: an array of {@code {pattern, reason}}; a repeated pattern is an error. */
    public static List< Exclusion > loadExclusions( final Path file ) throws IOException {
        final String name = file.getFileName().toString();
        final JsonElement root = parse( file );
        if ( !root.isJsonArray() ) {
            throw new CatalogueException( name + ": expected a JSON array of {pattern, reason}" );
        }
        final List< Exclusion > out = new ArrayList<>();
        final Set< String > seen = new LinkedHashSet<>();
        for ( int i = 0; i < root.getAsJsonArray().size(); i++ ) {
            final JsonShape shape = new JsonShape( root.getAsJsonArray().get( i ), name + ", entry[" + i + "]",
                    EXCLUSION_KEYS );
            final String pattern = shape.requiredText( "pattern" );
            if ( !seen.add( pattern ) ) {
                throw new CatalogueException( shape.where() + ": pattern \"" + pattern + "\" is listed twice" );
            }
            out.add( new Exclusion( pattern, shape.requiredText( "reason" ) ) );
        }
        return List.copyOf( out );
    }

    private static Area loadArea( final Path file ) throws IOException {
        final String name = file.getFileName().toString();
        final JsonShape shape = new JsonShape( parse( file ), name, AREA_KEYS );
        final String title = shape.requiredText( "area" );
        final int order = shape.requiredInt( "order" );
        final String intro = shape.requiredText( "intro" );
        final List< JsonShape > raw = shape.objects( "endpoints", ENDPOINT_KEYS, true );
        final List< Endpoint > endpoints = new ArrayList<>( raw.size() );
        for ( final JsonShape e : raw ) {
            endpoints.add( endpoint( e ) );
        }
        return new Area( title, order, intro, List.copyOf( endpoints ), name );
    }

    private static Endpoint endpoint( final JsonShape e ) {
        final String method = e.requiredChoice( "method", METHODS );
        final String path = e.requiredText( "path" );
        final String pattern = e.requiredText( "pattern" );
        requireSlash( e, "path", path );
        requireSlash( e, "pattern", pattern );
        return new Endpoint( method, path, pattern, e.requiredText( "summary" ),
                e.requiredChoice( "auth", AUTHS ), e.optionalText( "authNote", "" ),
                e.requiredChoice( "rateTier", RATE_TIERS ),
                params( e ), responseFields( e ), errors( e ), example( e ), e.requiredText( "source" ) );
    }

    private static void requireSlash( final JsonShape e, final String key, final String value ) {
        if ( !value.startsWith( "/" ) ) {
            throw new CatalogueException( e.where() + ": \"" + key + "\" must start with / but is \"" + value + "\"" );
        }
    }

    private static List< Param > params( final JsonShape e ) {
        final List< Param > out = new ArrayList<>();
        for ( final JsonShape p : e.objects( "params", PARAM_KEYS, false ) ) {
            out.add( new Param( p.requiredText( "name" ), p.requiredChoice( "in", PARAM_LOCATIONS ),
                    p.requiredBoolean( "required" ), p.optionalText( "default", "" ), p.requiredText( "description" ) ) );
        }
        return List.copyOf( out );
    }

    private static List< ResponseField > responseFields( final JsonShape e ) {
        final List< ResponseField > out = new ArrayList<>();
        for ( final JsonShape r : e.objects( "response", RESPONSE_KEYS, false ) ) {
            out.add( new ResponseField( r.requiredText( "field" ), r.requiredText( "type" ), r.requiredText( "description" ) ) );
        }
        return List.copyOf( out );
    }

    private static List< ErrorRow > errors( final JsonShape e ) {
        final List< ErrorRow > out = new ArrayList<>();
        for ( final JsonShape r : e.objects( "errors", ERROR_KEYS, false ) ) {
            final int status = r.requiredInt( "status" );
            if ( status < 100 || status > 599 ) {
                throw new CatalogueException( r.where() + ": \"status\" must be an HTTP status (100-599) but is " + status );
            }
            out.add( new ErrorRow( status, r.requiredText( "when" ) ) );
        }
        return List.copyOf( out );
    }

    private static Example example( final JsonShape e ) {
        final JsonShape ex = e.object( "example", EXAMPLE_KEYS );
        return ex == null ? null : new Example( ex.requiredText( "request" ), ex.requiredTextOrJson( "response" ) );
    }

    private static void rejectDuplicates( final Area area, final Map< String, String > seen ) {
        for ( int i = 0; i < area.endpoints().size(); i++ ) {
            final Endpoint endpoint = area.endpoints().get( i );
            final String here = area.file() + ", endpoints[" + i + "]";
            final String earlier = seen.putIfAbsent( endpoint.key(), here );
            if ( earlier != null ) {
                throw new CatalogueException( here + " (" + endpoint.key() + "): duplicate method+path, already defined at "
                        + earlier );
            }
        }
    }

    private static JsonElement parse( final Path file ) throws IOException {
        if ( !Files.isRegularFile( file ) ) {
            throw new CatalogueException( file + ": file does not exist" );
        }
        try ( Reader reader = Files.newBufferedReader( file, StandardCharsets.UTF_8 ) ) {
            return JsonParser.parseReader( reader );
        } catch ( final JsonParseException e ) {
            throw new CatalogueException( file.getFileName() + ": not valid JSON: " + e.getMessage(), e );
        }
    }
}
