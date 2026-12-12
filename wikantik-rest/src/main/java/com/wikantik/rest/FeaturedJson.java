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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.wikantik.featured.CuratedEntry;
import com.wikantik.featured.CurationConfig;
import com.wikantik.featured.CurationUpdate;
import com.wikantik.featured.EngagementSettings;
import com.wikantik.featured.FeaturedPage;
import com.wikantik.featured.FeaturedSelection;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The JSON mapping shared by {@link FeaturedResource} and {@link AdminFeaturedResource}. */
final class FeaturedJson {

    private FeaturedJson() {}

    static List< Map< String, Object > > pages( final List< FeaturedPage > pages ) {
        final List< Map< String, Object > > out = new ArrayList<>( pages.size() );
        for ( final FeaturedPage p : pages ) {
            final Map< String, Object > m = new LinkedHashMap<>();
            m.put( "canonicalId", p.canonicalId() );
            m.put( "slug", p.slug() );
            m.put( "title", p.title() );
            m.put( "summary", p.summary() );
            out.add( m );
        }
        return out;
    }

    static Map< String, Object > config( final CurationConfig c ) {
        final List< Map< String, Object > > curated = new ArrayList<>();
        for ( final CuratedEntry e : c.curated() ) {
            final Map< String, Object > m = new LinkedHashMap<>();
            m.put( "id", e.id() );
            m.put( "title", e.title() );
            m.put( "summary", e.summary() );
            curated.add( m );
        }
        final Map< String, Object > engagement = new LinkedHashMap<>();
        engagement.put( "days", c.engagement().days() );
        engagement.put( "metric", c.engagement().metric() );
        engagement.put( "minVisitors", c.engagement().minVisitors() );
        final Map< String, Object > out = new LinkedHashMap<>();
        out.put( "source", c.source() );
        out.put( "curated", curated );
        out.put( "engagement", engagement );
        out.put( "updatedBy", c.updatedBy() );
        out.put( "updatedAt", c.updatedAt() == null ? null : c.updatedAt().toString() );
        return out;
    }

    /**
     * Reads a PUT body; absent members stay null (keep). A curated {@code slug} resolves to its canonical id.
     *
     * @throws IllegalArgumentException with a client-safe message on any malformed or unresolvable member
     */
    static CurationUpdate update( final JsonObject body, final FeaturedSelection selection ) {
        final String source = text( body, "source" );
        List< CuratedEntry > curated = null;
        if ( body.has( "curated" ) && !body.get( "curated" ).isJsonNull() ) {
            if ( !body.get( "curated" ).isJsonArray() ) {
                throw new IllegalArgumentException( "curated must be an array" );
            }
            curated = curated( body.getAsJsonArray( "curated" ), selection );
        }
        EngagementSettings engagement = null;
        if ( body.has( "engagement" ) && !body.get( "engagement" ).isJsonNull() ) {
            if ( !body.get( "engagement" ).isJsonObject() ) {
                throw new IllegalArgumentException( "engagement must be an object" );
            }
            engagement = engagement( body.getAsJsonObject( "engagement" ), selection.config().engagement() );
        }
        return new CurationUpdate( source, curated, engagement );
    }

    private static List< CuratedEntry > curated( final JsonArray items, final FeaturedSelection selection ) {
        final List< CuratedEntry > out = new ArrayList<>();
        for ( final JsonElement el : items ) {
            if ( !el.isJsonObject() ) {
                throw new IllegalArgumentException( "each curated item must be an object" );
            }
            final JsonObject o = el.getAsJsonObject();
            String id = text( o, "id" );
            final String slug = text( o, "slug" );
            if ( id == null && slug != null ) {
                id = selection.canonicalIdOf( slug )
                        .orElseThrow( () -> new IllegalArgumentException( "unknown page slug: " + slug ) );
            }
            if ( id == null ) {
                throw new IllegalArgumentException( "each curated entry needs an id or a slug" );
            }
            out.add( new CuratedEntry( id, text( o, "title" ), text( o, "summary" ) ) );
        }
        return out;
    }

    private static EngagementSettings engagement( final JsonObject o, final EngagementSettings current ) {
        final String metric = text( o, "metric" );
        return new EngagementSettings( number( o, "days", current.days() ), metric == null ? current.metric() : metric,
                number( o, "minVisitors", current.minVisitors() ) );
    }

    private static String text( final JsonObject o, final String key ) {
        final JsonElement el = o.get( key );
        if ( el == null || el.isJsonNull() ) {
            return null;
        }
        if ( !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString() ) {
            throw new IllegalArgumentException( key + " must be a string" );
        }
        final String value = el.getAsString();
        return value.isBlank() ? null : value;
    }

    private static int number( final JsonObject o, final String key, final int dflt ) {
        final JsonElement el = o.get( key );
        if ( el == null || el.isJsonNull() ) {
            return dflt;
        }
        if ( !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber() ) {
            throw new IllegalArgumentException( key + " must be a number" );
        }
        final double d = el.getAsDouble();
        if ( d != Math.rint( d ) || Math.abs( d ) > Integer.MAX_VALUE ) {
            throw new IllegalArgumentException( key + " must be a whole number" );
        }
        return ( int ) d;
    }
}
