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

/**
 * Narrows the administrators' list; a null component does not narrow (DPA-40).
 *
 * @param page a canonical id, a page's current name, or the name a record was written under
 */
public record AttestationFilter( String page, AttestationKind kind, String sourceProduct ) {

    /** Every record. */
    public static final AttestationFilter ALL = new AttestationFilter( null, null, null );
}
