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
package com.wikantik.rest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The servlet and filter registrations, read from wikantik-war's surface inventory (this module cannot depend on the
 * WAR). {@code ContainerSurfaceTest} there keeps the file true to what the container is told to run.
 */
final class SurfaceInventory {

    static final Path FILE = Path.of( "..", "wikantik-war", "src", "main", "surface", "container-surface.json" );

    record Declaration( String name, String className, List< String > patterns ) { }

    private SurfaceInventory() {}

    /** The filters, in chain order. */
    static List< Declaration > filters() throws IOException {
        return read( "filters" );
    }

    static List< Declaration > servlets() throws IOException {
        return read( "servlets" );
    }

    private static List< Declaration > read( final String section ) throws IOException {
        final JsonObject root = JsonParser.parseString( Files.readString( FILE, StandardCharsets.UTF_8 ) ).getAsJsonObject();
        final List< Declaration > out = new ArrayList<>();
        for ( final JsonElement element : root.getAsJsonArray( section ) ) {
            final JsonObject d = element.getAsJsonObject();
            out.add( new Declaration( d.get( "name" ).getAsString(), d.get( "class" ).getAsString(),
                    d.getAsJsonArray( "patterns" ).asList().stream().map( JsonElement::getAsString ).toList() ) );
        }
        return out;
    }
}
