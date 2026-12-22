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
package com.wikantik.scim;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.Locale;

/**
 * Interprets a SCIM PatchOp (RFC 7644 §3.5.2), supporting the subset IdPs use:
 * add/remove/replace on simple paths. The load-bearing case is toggling
 * {@code active}; other simple attribute changes are surfaced for the resource to
 * apply. Complex value-path filters (e.g. {@code emails[type eq "work"]}) are
 * rejected.
 */
public final class ScimPatchApplier {

    public static final class UnsupportedPatchException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        private final String scimType;

        public UnsupportedPatchException( final String m ) { this( "invalidPath", m ); }

        public UnsupportedPatchException( final String scimType, final String m ) {
            super( m );
            this.scimType = scimType;
        }

        /** The RFC 7644 section 3.12 {@code scimType} to answer with. */
        public String scimType() { return scimType; }
    }

    /** What the patch asks for. {@code activeChange} is non-null when the patch
     *  toggles active; {@code attributes} holds other simple replace/add values. */
    public record Result( Boolean activeChange, JsonObject attributes ) {}

    /** Attributes a PATCH {@code remove} may clear. */
    private static final java.util.Set<String> REMOVABLE = java.util.Set.of( "emails", "externalId" );
    /** Attributes that exist but are required or read-only, so cannot be removed. */
    private static final java.util.Set<String> PROTECTED = java.util.Set.of(
            "active", "userName", "displayName", "name", "name.formatted", "id", "meta", "schemas" );

    private ScimPatchApplier() {}

    private static boolean activeValue( final JsonElement value ) {
        if ( value == null || value.isJsonNull() ) {
            throw new UnsupportedPatchException( "invalidValue", "'active' requires a value" );
        }
        return value.getAsBoolean();
    }

    /**
     * Accumulates the effect of the operations in order. {@code activeChange} is last-writer-wins
     * across operations, and {@code attrs} keeps insertion order, so the order operations are
     * applied in is observable and must follow the request.
     */
    private static final class Accumulator {
        Boolean activeChange;
        final JsonObject attrs = new JsonObject();
    }

    /**
     * Applies each operation of a PatchOp in request order.
     *
     * @throws ScimBodyException when a value has the wrong shape (an operation that is not an object, a non-string path)
     * @throws UnsupportedPatchException for a missing Operations array, a complex path, an unknown
     *         op, or an unremovable attribute (each carries the RFC 7644 section 3.12 scimType)
     */
    public static Result apply( final JsonObject patchOp ) {
        return ScimBodyException.guard( () -> applyOperations( patchOp ) );
    }

    private static Result applyOperations( final JsonObject patchOp ) {
        if ( !patchOp.has( "Operations" ) || !patchOp.get( "Operations" ).isJsonArray() ) {
            throw new UnsupportedPatchException( "PatchOp missing Operations array" );
        }
        final Accumulator acc = new Accumulator();
        for ( final JsonElement opEl : patchOp.getAsJsonArray( "Operations" ) ) {
            applyOperation( opEl.getAsJsonObject(), acc );
        }
        return new Result( acc.activeChange, acc.attrs );
    }

    /** Validates the path, then dispatches on the (case-insensitive) op name. */
    private static void applyOperation( final JsonObject op, final Accumulator acc ) {
        final String operation = op.has( "op" ) ? op.get( "op" ).getAsString().toLowerCase( Locale.ROOT ) : "";
        final String path = op.has( "path" ) && !op.get( "path" ).isJsonNull()
                ? op.get( "path" ).getAsString() : null;
        // Value filters ("emails[type eq ...]") and dotted paths with embedded filters are out of scope.
        if ( path != null && ( path.contains( "[" ) || path.contains( "." ) && path.contains( " " ) ) ) {
            throw new UnsupportedPatchException( "Complex PATCH path not supported: " + path );
        }
        switch ( operation ) {
            case "replace", "add" -> applySet( op, path, acc );
            case "remove" -> applyRemove( path, acc );
            default -> throw new UnsupportedPatchException( "Unsupported op: " + operation );
        }
    }

    /**
     * add/replace. Three shapes, checked in this order: {@code path=active} toggles active; no path
     * with an object value carries the attributes (Entra style, where {@code active} may ride along);
     * any other path sets that attribute. A no-path op with a non-object value is silently ignored.
     */
    private static void applySet( final JsonObject op, final String path, final Accumulator acc ) {
        if ( "active".equals( path ) ) {
            acc.activeChange = activeValue( op.get( "value" ) );
        } else if ( path == null && op.has( "value" ) && op.get( "value" ).isJsonObject() ) {
            final JsonObject v = op.getAsJsonObject( "value" );
            if ( v.has( "active" ) ) {
                acc.activeChange = activeValue( v.get( "active" ) );
            }
            v.entrySet().forEach( e -> {
                if ( !"active".equals( e.getKey() ) ) {
                    acc.attrs.add( e.getKey(), e.getValue() );
                }
            } );
        } else if ( path != null ) {
            acc.attrs.add( path, op.get( "value" ) );
        }
    }

    /**
     * remove. A removed simple attribute is represented as JSON null. Only attributes that may be
     * empty can be removed; the rest are required or read-only (RFC 7644 section 3.5.2.3). A remove
     * without a path is ignored.
     */
    private static void applyRemove( final String path, final Accumulator acc ) {
        if ( path == null ) {
            return;
        }
        if ( REMOVABLE.contains( path ) ) {
            acc.attrs.add( path, com.google.gson.JsonNull.INSTANCE );
        } else if ( PROTECTED.contains( path ) ) {
            throw new UnsupportedPatchException( "mutability", "Cannot remove '" + path + "'" );
        } else {
            throw new UnsupportedPatchException( "noTarget", "No such attribute to remove: " + path );
        }
    }
}
