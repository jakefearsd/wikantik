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
package com.wikantik.attestation;

import java.time.Instant;
import java.util.Objects;

/**
 * The content of an attestation as its writer states it. It holds no page text (DPA-23).
 *
 * @param kind           what is attested; not {@link AttestationKind#UNKNOWN} for a record to be written
 * @param canonicalId    the page
 * @param slug           the page's name when recorded
 * @param version        the version that holds the text; null for {@code withdrawn}
 * @param bodyHash       {@code v1:<hex>}; null for {@code withdrawn}
 * @param withdraws      the id a {@code withdrawn} record takes back, else null
 * @param byName         the person's display name
 * @param byRef          the caller's own reference to the person, or null
 * @param note           or null
 * @param actedAt        when the person acted
 * @param sourceProduct  the calling product
 * @param sourceItem     or null
 * @param sourceUrl      or null
 * @param keyOwner       owner of the key that wrote it, or the administrator
 * @param idempotencyKey unique per key owner
 * @param requestHash    64 hex characters, to tell a repeat from a conflict
 */
public record NewAttestation( AttestationKind kind, String canonicalId, String slug, Integer version, String bodyHash,
                              Long withdraws, String byName, String byRef, String note, Instant actedAt,
                              String sourceProduct, String sourceItem, String sourceUrl, String keyOwner,
                              String idempotencyKey, String requestHash ) {

    public NewAttestation {
        Objects.requireNonNull( kind, "kind" );
    }
}
