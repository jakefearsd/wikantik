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

import java.util.Locale;

/** What an attestation says (DPA-14). */
public enum AttestationKind {
    /** A person approved this text as the intent to build. */
    APPROVED,
    /** A person confirmed that this text describes what was built. */
    BUILT,
    /** A person took back an earlier attestation. */
    WITHDRAWN,
    /** A stored kind this build does not know: it can be read and listed, never written. */
    UNKNOWN;

    /** The spelling stored in the database and used by the API. */
    public String wire() {
        return name().toLowerCase( Locale.ROOT );
    }

    /** The kind spelled {@code value}, or {@link #UNKNOWN}. */
    public static AttestationKind fromWire( final String value ) {
        for ( final AttestationKind kind : values() ) {
            if ( kind.wire().equals( value ) ) {
                return kind;
            }
        }
        return UNKNOWN;
    }
}
