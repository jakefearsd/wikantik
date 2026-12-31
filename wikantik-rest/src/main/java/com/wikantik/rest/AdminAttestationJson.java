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
import com.google.gson.JsonObject;
import com.wikantik.attestation.AttestationAdmin;
import com.wikantik.attestation.PageAttestation;

/** The administrators' list as JSON. Unlike {@link AttestationJson} it holds every stored field (DPA-40). */
final class AdminAttestationJson {

    private AdminAttestationJson() {
    }

    static JsonObject list( final AttestationAdmin.Listing listing, final AttestationAdmin.Query query ) {
        final JsonArray rows = new JsonArray();
        listing.rows().forEach( row -> rows.add( json( row ) ) );
        final JsonObject json = new JsonObject();
        json.add( "attestations", rows );
        json.addProperty( "limit", query.limit() );
        json.addProperty( "offset", query.offset() );
        json.addProperty( "hasMore", listing.more() );
        return json;
    }

    /** One record with every stored field: this view is the administrator's. */
    private static JsonObject json( final AttestationAdmin.Row row ) {
        final PageAttestation record = row.attestation();
        final JsonObject json = new JsonObject();
        json.addProperty( "id", record.id() );
        json.addProperty( "kind", record.content().kind().wire() );
        json.addProperty( "canonicalId", record.content().canonicalId().strip() );
        json.addProperty( "slug", record.content().slug() );
        json.addProperty( "version", record.content().version() );
        json.addProperty( "bodyHash", record.content().bodyHash() );
        json.addProperty( "withdraws", record.content().withdraws() );
        final JsonObject by = new JsonObject();
        by.addProperty( "name", record.content().byName() );
        by.addProperty( "ref", record.content().byRef() );
        json.add( "by", by );
        json.addProperty( "note", record.content().note() );
        json.addProperty( "at", record.content().actedAt().toString() );
        json.addProperty( "recordedAt", record.recordedAt().toString() );
        final JsonObject source = new JsonObject();
        source.addProperty( "product", record.content().sourceProduct() );
        source.addProperty( "item", record.content().sourceItem() );
        source.addProperty( "url", record.content().sourceUrl() );
        json.add( "source", source );
        json.addProperty( "keyOwner", record.content().keyOwner() );
        json.addProperty( "idempotencyKey", record.content().idempotencyKey() );
        json.addProperty( "requestHash", record.content().requestHash() );
        json.addProperty( "pageExists", row.pageExists() );
        json.addProperty( "pageName", row.pageName() );
        json.addProperty( "currentVersion", row.currentVersion() );
        json.addProperty( "textStatus", row.textStatus() == null ? null : row.textStatus().wire() );
        return json;
    }
}
