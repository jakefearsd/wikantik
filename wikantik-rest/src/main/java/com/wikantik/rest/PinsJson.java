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
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.wikantik.attestation.PageAttestation;
import com.wikantik.attestation.PinReads;
import com.wikantik.attestation.RequirementSection;
import com.wikantik.util.WikiPageUrls;

import java.util.List;
import java.util.Locale;

/** The answers of {@link PinsResource} as JSON, with the field names of {@code SimpleAgilityDesignApprovalApi}. */
final class PinsJson {

    private PinsJson() {
    }

    /** A page described for pinning (DPA-10). */
    static JsonObject page( final PinReads.Description page, final String base, final boolean restricted ) {
        final String url = WikiPageUrls.page( base, page.slug() );
        final JsonObject json = new JsonObject();
        json.addProperty( "canonicalId", page.canonicalId() );
        json.addProperty( "slug", page.slug() );
        json.addProperty( "title", page.title() );
        json.addProperty( "url", url );
        json.addProperty( "version", page.version() );
        json.addProperty( "bodyHash", page.bodyHash() );
        json.addProperty( "restricted", restricted );
        final JsonArray sections = new JsonArray();
        for ( final RequirementSection section : page.sections().sections() ) {
            final JsonObject one = new JsonObject();
            one.addProperty( "id", section.id() );
            one.addProperty( "heading", section.heading() );
            one.addProperty( "level", section.level() );
            one.addProperty( "hash", section.hash() );
            if ( page.sections().ambiguousIds().contains( section.id() ) ) {
                one.addProperty( "ambiguous", true );
            }
            sections.add( one );
        }
        json.add( "sections", sections );
        json.addProperty( "state", page.approval().state().wire() );
        json.add( "approved", record( page.approval().approved() ) );
        json.add( "built", record( page.approval().built() ) );
        json.addProperty( "approvedTextAvailable", page.approvedTextAvailable() );
        final PinReads.Difference difference = page.difference();
        if ( difference != null ) {
            final JsonObject changed = new JsonObject();
            changed.add( "changed", strings( difference.changed() ) );
            changed.add( "added", strings( difference.added() ) );
            changed.add( "removed", strings( difference.removed() ) );
            changed.addProperty( "outsideRequirements", difference.outsideRequirements() );
            json.add( "changedSinceApproval", changed );
            json.addProperty( "diffUrl",
                    diffUrl( base, page.slug(), page.approval().approved().content().version(), page.version() ) );
        }
        return json;
    }

    /** The wiki's diff page of {@code slug} from one version to another, for a person. */
    static String diffUrl( final String base, final String slug, final Integer from, final Integer to ) {
        final String url = WikiPageUrls.page( base, slug );
        return base + "/diff/" + url.substring( url.lastIndexOf( '/' ) + 1 ) + "?from=" + from + "&to=" + to;
    }

    private static JsonElement record( final PageAttestation record ) {
        if ( record == null ) {
            return JsonNull.INSTANCE;
        }
        final JsonObject json = new JsonObject();
        json.addProperty( "id", record.id() );
        json.addProperty( "version", record.content().version() );
        json.addProperty( "bodyHash", record.content().bodyHash() );
        json.addProperty( "by", record.content().byName() );
        json.addProperty( "at", record.content().actedAt().toString() );
        return json;
    }

    private static JsonArray strings( final List< String > values ) {
        final JsonArray array = new JsonArray();
        values.forEach( array::add );
        return array;
    }

    /** The answer to a check (DPA-12). */
    static JsonObject results( final List< PinReads.Checked > checked ) {
        final JsonArray results = new JsonArray();
        for ( final PinReads.Checked pin : checked ) {
            final JsonObject one = new JsonObject();
            one.addProperty( "ref", pin.ref() );
            one.addProperty( "result", pin.result().name().toLowerCase( Locale.ROOT ) );
            if ( pin.pageState() != null ) {
                one.addProperty( "currentVersion", pin.currentVersion() );
                if ( pin.currentHash() != null ) {
                    one.addProperty( "currentHash", pin.currentHash() );
                }
                one.addProperty( "pageState", pin.pageState().wire() );
            }
            results.add( one );
        }
        final JsonObject json = new JsonObject();
        json.add( "results", results );
        return json;
    }

    /** A part of the change list (DPA-13). */
    static JsonObject changes( final PinReads.Changes changes, final String next ) {
        final JsonArray rows = new JsonArray();
        for ( final PinReads.Change change : changes.changes() ) {
            final JsonObject one = new JsonObject();
            one.addProperty( "canonicalId", change.row().canonicalId().strip() );
            one.addProperty( "version", change.row().version() );
            one.addProperty( "bodyHash", change.row().bodyHash() );
            one.addProperty( "state", change.state().wire() );
            one.addProperty( "at", change.row().changedAt().toString() );
            one.addProperty( "deleted", change.row().deleted() );
            rows.add( one );
        }
        final JsonObject json = new JsonObject();
        json.add( "changes", rows );
        json.addProperty( "next", next );
        json.addProperty( "more", changes.more() );
        return json;
    }
}
