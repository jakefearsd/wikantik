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
import com.wikantik.attestation.ApprovalState;
import com.wikantik.attestation.AttestationKind;
import com.wikantik.attestation.NewAttestation;
import com.wikantik.attestation.PageAttestation;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The answers of {@link AttestationsResource} as JSON (DPA-14, DPA-15). The caller's {@code by.ref} is never in one.
 */
final class AttestationJson {

    private AttestationJson() {
    }

    /** One record, with the page's state. */
    static JsonObject record( final PageAttestation record, final ApprovalState state ) {
        final NewAttestation content = record.content();
        final JsonObject json = new JsonObject();
        json.addProperty( "id", record.id() );
        json.addProperty( "kind", content.kind().wire() );
        json.addProperty( "canonicalId", content.canonicalId().strip() );
        json.addProperty( "version", content.version() );
        json.addProperty( "bodyHash", content.bodyHash() );
        if ( content.withdraws() != null ) {
            json.addProperty( "withdraws", content.withdraws() );
        }
        json.addProperty( "by", content.byName() );
        json.addProperty( "at", content.actedAt().toString() );
        json.addProperty( "recordedAt", record.recordedAt().toString() );
        json.addProperty( "state", state.wire() );
        return json;
    }

    /**
     * A page's records, newest first. A withdrawal is newer than what it takes back, so a list that holds a record
     * holds its withdrawal too.
     */
    static JsonObject list( final List< PageAttestation > records, final ApprovalState state ) {
        final Map< Long, PageAttestation > withdrawals = records.stream()
                .filter( r -> r.content().kind() == AttestationKind.WITHDRAWN )
                .collect( Collectors.toMap( r -> r.content().withdraws(), Function.identity() ) );
        final JsonArray rows = new JsonArray();
        for ( final PageAttestation record : records ) {
            final JsonObject one = record( record, state );
            final JsonObject source = new JsonObject();
            source.addProperty( "product", record.content().sourceProduct() );
            source.addProperty( "item", record.content().sourceItem() );
            source.addProperty( "url", record.content().sourceUrl() );
            one.add( "source", source );
            one.addProperty( "note", record.content().note() );
            final PageAttestation withdrawal = withdrawals.get( record.id() );
            if ( withdrawal != null ) {
                one.addProperty( "withdrawnBy", withdrawal.content().byName() );
            }
            rows.add( one );
        }
        final JsonObject json = new JsonObject();
        json.add( "attestations", rows );
        return json;
    }
}
