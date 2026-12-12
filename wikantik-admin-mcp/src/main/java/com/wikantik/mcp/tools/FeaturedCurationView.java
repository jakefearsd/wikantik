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
package com.wikantik.mcp.tools;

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

/** Maps Featured curation to and from the MCP tools' argument and output shapes (the same shape as {@code /admin/featured}). */
final class FeaturedCurationView {

    private FeaturedCurationView() {}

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

    /** The current selection, capped at {@link FeaturedSelection#MAX_CAP}. */
    static List< Map< String, Object > > selection( final FeaturedSelection service ) {
        return pages( service.select( FeaturedSelection.MAX_CAP ) );
    }

    /**
     * Reads the tool arguments; absent or null members mean keep. A curated {@code slug} resolves to its canonical id.
     *
     * @throws IllegalArgumentException with a client-safe message on any malformed or unresolvable member
     */
    static CurationUpdate update( final Map< String, Object > args, final FeaturedSelection service ) {
        final String source = text( args, "source" );
        List< CuratedEntry > curated = null;
        final Object c = args.get( "curated" );
        if ( c != null ) {
            if ( !( c instanceof List< ? > items ) ) {
                throw new IllegalArgumentException( "curated must be an array" );
            }
            curated = curated( items, service );
        }
        EngagementSettings engagement = null;
        final Object e = args.get( "engagement" );
        if ( e != null ) {
            if ( !( e instanceof Map< ?, ? > m ) ) {
                throw new IllegalArgumentException( "engagement must be an object" );
            }
            engagement = engagement( m, service.config().engagement() );
        }
        return new CurationUpdate( source, curated, engagement );
    }

    private static List< CuratedEntry > curated( final List< ? > items, final FeaturedSelection service ) {
        final List< CuratedEntry > out = new ArrayList<>();
        for ( final Object item : items ) {
            if ( !( item instanceof Map< ?, ? > o ) ) {
                throw new IllegalArgumentException( "each curated item must be an object" );
            }
            String id = text( o, "id" );
            final String slug = text( o, "slug" );
            if ( id == null && slug != null ) {
                id = service.canonicalIdOf( slug )
                        .orElseThrow( () -> new IllegalArgumentException( "unknown page slug: " + slug ) );
            }
            if ( id == null ) {
                throw new IllegalArgumentException( "each curated entry needs an id or a slug" );
            }
            out.add( new CuratedEntry( id, text( o, "title" ), text( o, "summary" ) ) );
        }
        return out;
    }

    private static EngagementSettings engagement( final Map< ?, ? > o, final EngagementSettings current ) {
        final String metric = text( o, "metric" );
        return new EngagementSettings( number( o, "days", current.days() ),
                metric == null ? current.metric() : metric, number( o, "minVisitors", current.minVisitors() ) );
    }

    private static String text( final Map< ?, ? > o, final String key ) {
        final Object v = o.get( key );
        if ( v == null ) {
            return null;
        }
        if ( !( v instanceof String s ) ) {
            throw new IllegalArgumentException( key + " must be a string" );
        }
        return s.isBlank() ? null : s;
    }

    private static int number( final Map< ?, ? > o, final String key, final int dflt ) {
        final Object v = o.get( key );
        if ( v == null ) {
            return dflt;
        }
        if ( !( v instanceof Number n ) ) {
            throw new IllegalArgumentException( key + " must be a number" );
        }
        final double d = n.doubleValue();
        if ( d != Math.rint( d ) || Math.abs( d ) > Integer.MAX_VALUE ) {
            throw new IllegalArgumentException( key + " must be a whole number" );
        }
        return ( int ) d;
    }
}
