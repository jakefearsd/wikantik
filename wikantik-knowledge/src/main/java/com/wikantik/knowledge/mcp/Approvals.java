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
package com.wikantik.knowledge.mcp;

import com.wikantik.attestation.ApprovalViews;

import java.util.Collection;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The `approval` objects of one caller view's answers (DPA-21). `people` is true for the agent view alone, so the
 * approver's name, the work item and its link go only to a key that covers `mcp_agent`. Nothing is read while the
 * feature is off (`views` then gives null).
 */
record Approvals( Supplier< ApprovalViews > views, boolean people ) {

    static final Approvals NONE = new Approvals( () -> null, false );

    /** By canonical id, without `changed`: for listings. */
    Map< String, Map< String, Object > > summaries( final Collection< String > canonicalIds ) {
        final ApprovalViews read = views.get();
        return read == null ? Map.of() : read.summaries( canonicalIds, people );
    }

    /** By canonical id, naming what changed: for where the page's text goes with it. */
    Map< String, Map< String, Object > > withChanges( final Collection< String > canonicalIds ) {
        final ApprovalViews read = views.get();
        return read == null ? Map.of() : read.withChanges( canonicalIds, people );
    }
}
