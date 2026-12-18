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
import com.wikantik.extractcli.apiref.CatalogueModel.Exclusion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CatalogueLoaderTest {

    @TempDir
    Path dir;

    /** A complete, valid endpoint object with the given method and path. */
    static String endpoint( final String method, final String path ) {
        return "{\"method\":\"" + method + "\",\"path\":\"" + path + "\",\"pattern\":\"" + path + "\","
                + "\"summary\":\"S.\",\"auth\":\"anonymous\",\"rateTier\":\"standard\",\"source\":\"XResource\"}";
    }

    static String area( final String title, final int order, final String... endpoints ) {
        return "{\"area\":\"" + title + "\",\"order\":" + order + ",\"intro\":\"I.\",\"endpoints\":["
                + String.join( ",", endpoints ) + "]}";
    }

    private void write( final String name, final String json ) throws IOException {
        Files.writeString( dir.resolve( name ), json, StandardCharsets.UTF_8 );
    }

    private CatalogueException loadFails() {
        return assertThrows( CatalogueException.class, () -> CatalogueLoader.load( dir ) );
    }

    @Test
    void loads_areas_in_order_then_name() throws Exception {
        write( "b.json", area( "Beta", 10, endpoint( "GET", "/api/b" ) ) );
        write( "a.json", area( "Alpha", 10, endpoint( "GET", "/api/a" ) ) );
        write( "c.json", area( "First", 5, endpoint( "GET", "/api/c" ) ) );

        final List< Area > areas = CatalogueLoader.load( dir );

        assertEquals( List.of( "First", "Alpha", "Beta" ), areas.stream().map( Area::area ).toList() );
    }

    @Test
    void optional_parts_default_to_empty() throws Exception {
        write( "a.json", area( "A", 1, endpoint( "GET", "/api/a" ) ) );

        final Endpoint e = CatalogueLoader.load( dir ).get( 0 ).endpoints().get( 0 );

        assertTrue( e.params().isEmpty() );
        assertTrue( e.response().isEmpty() );
        assertTrue( e.errors().isEmpty() );
        assertEquals( "", e.authNote() );
        assertEquals( null, e.example() );
    }

    @Test
    void reads_params_response_errors_and_example() throws Exception {
        write( "a.json", "{\"area\":\"A\",\"order\":1,\"intro\":\"I.\",\"endpoints\":[{"
                + "\"method\":\"GET\",\"path\":\"/api/a\",\"pattern\":\"/api/a\",\"summary\":\"S.\","
                + "\"auth\":\"session\",\"authNote\":\"needs view\",\"rateTier\":\"expensive\",\"source\":\"X\","
                + "\"params\":[{\"name\":\"q\",\"in\":\"query\",\"required\":true,\"default\":\"\",\"description\":\"D\"}],"
                + "\"response\":[{\"field\":\"f\",\"type\":\"string\",\"description\":\"D\"}],"
                + "\"errors\":[{\"status\":400,\"when\":\"bad\"}],"
                + "\"example\":{\"request\":\"curl x\",\"response\":\"{}\"}}]}" );

        final Endpoint e = CatalogueLoader.load( dir ).get( 0 ).endpoints().get( 0 );

        assertEquals( "q", e.params().get( 0 ).name() );
        assertTrue( e.params().get( 0 ).required() );
        assertEquals( "string", e.response().get( 0 ).type() );
        assertEquals( 400, e.errors().get( 0 ).status() );
        assertEquals( "curl x", e.example().request() );
        assertEquals( "needs view", e.authNote() );
    }

    @Test
    void unknown_endpoint_key_names_file_and_entry() throws Exception {
        write( "core.json", area( "A", 1, endpoint( "GET", "/api/a" ).replace( "}", ",\"summery\":\"x\"}" ) ) );

        final String message = loadFails().getMessage();

        assertTrue( message.contains( "core.json" ), message );
        assertTrue( message.contains( "endpoints[0]" ) && message.contains( "GET /api/a" ), message );
        assertTrue( message.contains( "summery" ), message );
    }

    @Test
    void unknown_area_key_is_refused() throws Exception {
        write( "core.json", area( "A", 1 ).replace( "\"order\"", "\"oder\":1,\"order\"" ) );

        assertTrue( loadFails().getMessage().contains( "oder" ) );
    }

    @Test
    void missing_required_endpoint_key_is_refused() throws Exception {
        write( "core.json", area( "A", 1, endpoint( "GET", "/api/a" ).replace( ",\"source\":\"XResource\"", "" ) ) );

        final String message = loadFails().getMessage();

        assertTrue( message.contains( "missing required key \"source\"" ), message );
        assertTrue( message.contains( "core.json" ) && message.contains( "GET /api/a" ), message );
    }

    @Test
    void missing_area_title_is_refused() throws Exception {
        write( "core.json", "{\"order\":1,\"intro\":\"I\",\"endpoints\":[]}" );

        assertTrue( loadFails().getMessage().contains( "missing required key \"area\"" ) );
    }

    @Test
    void bad_enum_values_are_refused() throws Exception {
        write( "core.json", area( "A", 1, endpoint( "GET", "/api/a" ).replace( "anonymous", "everyone" ) ) );
        final String auth = loadFails().getMessage();
        assertTrue( auth.contains( "\"auth\"" ) && auth.contains( "everyone" ) && auth.contains( "api-key" ), auth );

        write( "core.json", area( "A", 1, endpoint( "GET", "/api/a" ).replace( "standard", "fast" ) ) );
        assertTrue( loadFails().getMessage().contains( "\"rateTier\"" ) );

        write( "core.json", area( "A", 1, endpoint( "FETCH", "/api/a" ) ) );
        assertTrue( loadFails().getMessage().contains( "\"method\"" ) );
    }

    @Test
    void bad_param_location_and_error_status_are_refused() throws Exception {
        final String badParam = endpoint( "GET", "/api/a" ).replace( "}", ",\"params\":[{\"name\":\"q\",\"in\":\"cookie\","
                + "\"required\":false,\"description\":\"D\"}]}" );
        write( "core.json", area( "A", 1, badParam ) );
        final String in = loadFails().getMessage();
        assertTrue( in.contains( "params[0]" ) && in.contains( "\"in\"" ), in );

        final String badStatus = endpoint( "GET", "/api/a" ).replace( "}", ",\"errors\":[{\"status\":42,\"when\":\"w\"}]}" );
        write( "core.json", area( "A", 1, badStatus ) );
        assertTrue( loadFails().getMessage().contains( "errors[0]" ) );
    }

    @Test
    void path_must_start_with_slash() throws Exception {
        write( "core.json", area( "A", 1, endpoint( "GET", "api/a" ) ) );

        assertTrue( loadFails().getMessage().contains( "must start with /" ) );
    }

    @Test
    void duplicate_method_and_path_across_files_names_both_places() throws Exception {
        write( "a.json", area( "A", 1, endpoint( "GET", "/api/x" ) ) );
        write( "b.json", area( "B", 2, endpoint( "GET", "/api/y" ), endpoint( "GET", "/api/x" ) ) );

        final String message = loadFails().getMessage();

        assertTrue( message.contains( "b.json, endpoints[1]" ), message );
        assertTrue( message.contains( "duplicate" ) && message.contains( "a.json, endpoints[0]" ), message );
    }

    @Test
    void same_path_with_a_different_method_is_not_a_duplicate() throws Exception {
        write( "a.json", area( "A", 1, endpoint( "GET", "/api/x" ), endpoint( "POST", "/api/x" ) ) );

        assertEquals( 2, CatalogueLoader.load( dir ).get( 0 ).endpoints().size() );
    }

    @Test
    void invalid_json_names_the_file() throws Exception {
        write( "broken.json", "{ not json" );

        assertTrue( loadFails().getMessage().contains( "broken.json" ) );
    }

    @Test
    void empty_or_missing_directory_is_refused() {
        assertTrue( loadFails().getMessage().contains( "no *.json" ) );
        assertThrows( CatalogueException.class, () -> CatalogueLoader.load( dir.resolve( "nope" ) ) );
    }

    @Test
    void exclusions_load_and_reject_unknown_keys_and_repeats() throws Exception {
        final Path file = dir.resolve( "exclusions.json" );
        Files.writeString( file, "[{\"pattern\":\"/api/legacy/*\",\"reason\":\"documented elsewhere\"}]" );
        final List< Exclusion > loaded = CatalogueLoader.loadExclusions( file );
        assertEquals( "/api/legacy/*", loaded.get( 0 ).pattern() );

        Files.writeString( file, "[{\"pattern\":\"/a/*\",\"reason\":\"r\",\"why\":\"x\"}]" );
        assertTrue( assertThrows( CatalogueException.class, () -> CatalogueLoader.loadExclusions( file ) )
                .getMessage().contains( "exclusions.json" ) );

        Files.writeString( file, "[{\"pattern\":\"/a/*\",\"reason\":\"r\"},{\"pattern\":\"/a/*\",\"reason\":\"s\"}]" );
        assertTrue( assertThrows( CatalogueException.class, () -> CatalogueLoader.loadExclusions( file ) )
                .getMessage().contains( "twice" ) );

        Files.writeString( file, "[{\"pattern\":\"/a/*\"}]" );
        assertTrue( assertThrows( CatalogueException.class, () -> CatalogueLoader.loadExclusions( file ) )
                .getMessage().contains( "\"reason\"" ) );
    }
}
