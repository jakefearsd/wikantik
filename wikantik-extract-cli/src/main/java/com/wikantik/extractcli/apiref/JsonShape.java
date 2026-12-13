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

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * A JSON object read against a fixed schema: unknown keys are refused at construction, and every accessor names the
 * file and entry in its error.
 */
final class JsonShape {

    private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create();

    private final JsonObject object;
    private final String where;

    /** @param where the file and entry this object came from, quoted in every error */
    JsonShape( final JsonElement element, final String where, final Set< String > allowedKeys ) {
        if ( element == null || !element.isJsonObject() ) {
            throw new CatalogueException( where + ": expected a JSON object" );
        }
        this.object = element.getAsJsonObject();
        final String label = peekLabel();
        this.where = label.isEmpty() ? where : where + " (" + label + ")";
        final Set< String > unknown = new TreeSet<>( object.keySet() );
        unknown.removeAll( allowedKeys );
        if ( !unknown.isEmpty() ) {
            throw new CatalogueException( this.where + ": unknown key(s) " + unknown + "; allowed keys are "
                    + new TreeSet<>( allowedKeys ) );
        }
    }

    String where() {
        return where;
    }

    /** {@code METHOD path} as far as the entry carries them as strings, for naming it in an error; may be empty. */
    String peekLabel() {
        final String method = peek( "method" );
        final String path = peek( "path" );
        return ( method + " " + path ).trim();
    }

    private String peek( final String key ) {
        final JsonElement el = object.get( key );
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString() ? el.getAsString() : "";
    }

    /** A required string key (may not be blank). */
    String requiredText( final String key ) {
        final String value = optionalText( key, null );
        if ( value == null || value.isBlank() ) {
            throw new CatalogueException( where + ": missing required key \"" + key + "\"" );
        }
        return value;
    }

    /** An optional string key; {@code fallback} when absent. */
    String optionalText( final String key, final String fallback ) {
        final JsonElement el = object.get( key );
        if ( el == null || el.isJsonNull() ) {
            return fallback;
        }
        if ( !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString() ) {
            throw new CatalogueException( where + ": \"" + key + "\" must be a string" );
        }
        return el.getAsString();
    }

    /**
     * A required key holding text, or a JSON object or array that is written out as pretty-printed JSON (so an
     * example response may be pasted as JSON rather than as an escaped string).
     */
    String requiredTextOrJson( final String key ) {
        final JsonElement el = object.get( key );
        if ( el != null && ( el.isJsonObject() || el.isJsonArray() ) ) {
            return PRETTY.toJson( el );
        }
        return requiredText( key );
    }

    /** A required whole-number key. */
    int requiredInt( final String key ) {
        final JsonElement el = object.get( key );
        if ( el == null || el.isJsonNull() ) {
            throw new CatalogueException( where + ": missing required key \"" + key + "\"" );
        }
        if ( !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber() ) {
            throw new CatalogueException( where + ": \"" + key + "\" must be a number" );
        }
        final double d = el.getAsDouble();
        if ( d != Math.rint( d ) ) {
            throw new CatalogueException( where + ": \"" + key + "\" must be a whole number" );
        }
        return ( int ) d;
    }

    /** A required boolean key. */
    boolean requiredBoolean( final String key ) {
        final JsonElement el = object.get( key );
        if ( el == null || el.isJsonNull() ) {
            throw new CatalogueException( where + ": missing required key \"" + key + "\"" );
        }
        if ( !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean() ) {
            throw new CatalogueException( where + ": \"" + key + "\" must be true or false" );
        }
        return el.getAsBoolean();
    }

    /** True when the key is present and not null. */
    boolean has( final String key ) {
        final JsonElement el = object.get( key );
        return el != null && !el.isJsonNull();
    }

    /** A string key restricted to {@code allowed}. */
    String requiredChoice( final String key, final Set< String > allowed ) {
        final String value = requiredText( key );
        if ( !allowed.contains( value ) ) {
            throw new CatalogueException( where + ": \"" + key + "\" is \"" + value + "\"; it must be one of "
                    + new TreeSet<>( allowed ) );
        }
        return value;
    }

    /** An array of objects; empty when the key is absent. */
    List< JsonShape > objects( final String key, final Set< String > allowedKeys, final boolean required ) {
        final JsonElement el = object.get( key );
        if ( el == null || el.isJsonNull() ) {
            if ( required ) {
                throw new CatalogueException( where + ": missing required key \"" + key + "\"" );
            }
            return List.of();
        }
        if ( !el.isJsonArray() ) {
            throw new CatalogueException( where + ": \"" + key + "\" must be an array" );
        }
        final JsonArray array = el.getAsJsonArray();
        final List< JsonShape > out = new ArrayList<>( array.size() );
        for ( int i = 0; i < array.size(); i++ ) {
            out.add( new JsonShape( array.get( i ), where + ", " + key + "[" + i + "]", allowedKeys ) );
        }
        return out;
    }

    /** A nested object, or {@code null} when absent. */
    JsonShape object( final String key, final Set< String > allowedKeys ) {
        final JsonElement el = object.get( key );
        if ( el == null || el.isJsonNull() ) {
            return null;
        }
        return new JsonShape( el, where + ", " + key, allowedKeys );
    }
}
