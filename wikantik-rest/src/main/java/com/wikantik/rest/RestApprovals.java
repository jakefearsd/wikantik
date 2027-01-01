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

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.wikantik.WikiEngine;
import com.wikantik.api.briefing.ContextBriefing;
import com.wikantik.attestation.ApprovalViews;
import com.wikantik.attestation.AttestationStore;
import com.wikantik.knowledge.briefing.BriefingPages;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The approval reads of the REST controllers (DPA-21). */
final class RestApprovals {

    private static final Gson GSON = new Gson();

    private RestApprovals() {
    }

    /**
     * Null while the attestation feature is off: the engine then holds no store, and nothing is read. What the reads
     * return depends on the caller, so it is added to an answer and never cached with it.
     */
    static ApprovalViews of( final RestServletBase servlet ) {
        final AttestationStore store = servlet.getEngine() instanceof WikiEngine we
                ? we.getManager( AttestationStore.class ) : null;
        return store == null ? null : new ApprovalViews( store, servlet.getSubsystems().page().pages() );
    }

    /**
     * Puts `approval` on each of the page descriptors that has one, with one read for all of them. By page name,
     * never by the id a descriptor carries: a copy that keeps another page's id would otherwise show that page's
     * approval to a reader who may not see that page. No caller of the URLs that emit descriptors comes with a key
     * the wiki verifies, so no approver, work item or link.
     */
    static void describe( final RestServletBase servlet, final List< JsonObject > descriptors ) {
        final ApprovalViews views = of( servlet );
        if ( views == null || descriptors.isEmpty() ) {
            return;
        }
        final Map< String, Map< String, Object > > found = views.bySlug(
                descriptors.stream().map( RestApprovals::slugOf ).filter( java.util.Objects::nonNull ).toList(),
                java.util.Set.of(), false );
        for ( final JsonObject descriptor : descriptors ) {
            final Map< String, Object > approval = found.get( slugOf( descriptor ) );
            if ( approval != null ) {
                descriptor.add( "approval", GSON.toJsonTree( approval ) );
            }
        }
    }

    /** A descriptor's page name, or null for one that carries none: nothing is shown for it. */
    private static String slugOf( final JsonObject descriptor ) {
        final com.google.gson.JsonElement slug = descriptor.get( "slug" );
        return slug == null || slug.isJsonNull() ? null : slug.getAsString();
    }

    /** {@link #describe} for the page descriptors of a structure answer: its hub pages and page lists. */
    static void describeIn( final RestServletBase servlet, final JsonObject data ) {
        final List< JsonObject > descriptors = new ArrayList<>();
        addHub( descriptors, data );
        for ( final String list : List.of( "pages", "articles" ) ) {
            if ( data.has( list ) ) {
                data.getAsJsonArray( list ).forEach( e -> descriptors.add( e.getAsJsonObject() ) );
            }
        }
        if ( data.has( "clusters" ) ) {
            data.getAsJsonArray( "clusters" ).forEach( c -> addHub( descriptors, c.getAsJsonObject() ) );
        }
        describe( servlet, descriptors );
    }

    private static void addHub( final List< JsonObject > out, final JsonObject cluster ) {
        if ( cluster.has( "hub_page" ) ) {
            out.add( cluster.getAsJsonObject( "hub_page" ) );
        }
    }

    /**
     * The `approval` object of each of the briefing's pages that has one, by page name, with one read (DPA-21).
     * `people` is true only for an agent key.
     */
    static Map< String, Map< String, Object > > of( final RestServletBase servlet, final ContextBriefing briefing,
                                                    final boolean people ) {
        final ApprovalViews views = of( servlet );
        return views == null ? Map.of()
                : views.bySlug( BriefingPages.all( briefing ), BriefingPages.withText( briefing ), people );
    }

    /**
     * The briefing, with an entry in {@code pages} before the sections and items for each of its pages that has a
     * design approval; unchanged when none has.
     */
    static Object beside( final ContextBriefing briefing, final Map< String, Map< String, Object > > marks,
                          final Gson gson ) {
        if ( marks.isEmpty() ) {
            return briefing;
        }
        final Map< String, String > ids = new LinkedHashMap<>();
        briefing.sections().forEach( s -> ids.putIfAbsent( s.slug(), s.canonicalId() ) );
        briefing.items().forEach( i -> ids.putIfAbsent( i.slug(), i.canonicalId() ) );
        final JsonArray pages = new JsonArray();
        ids.forEach( ( slug, id ) -> {
            if ( marks.containsKey( slug ) ) {
                final JsonObject page = new JsonObject();
                page.addProperty( "slug", slug );
                page.addProperty( "canonicalId", id );
                page.add( "approval", gson.toJsonTree( marks.get( slug ) ) );
                pages.add( page );
            }
        } );
        final JsonObject out = new JsonObject();
        gson.toJsonTree( briefing ).getAsJsonObject().entrySet().forEach( e -> {
            if ( "sections".equals( e.getKey() ) ) {
                out.add( "pages", pages );
            }
            out.add( e.getKey(), e.getValue() );
        } );
        return out;
    }
}
