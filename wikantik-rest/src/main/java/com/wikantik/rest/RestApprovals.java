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

import com.wikantik.WikiEngine;
import com.wikantik.attestation.ApprovalViews;
import com.wikantik.attestation.AttestationStore;

/** The approval reads of the REST controllers (DPA-21). */
final class RestApprovals {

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
}
