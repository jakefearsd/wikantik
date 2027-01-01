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

import com.wikantik.api.knowledge.RetrievedPage;
import com.wikantik.attestation.ApprovalViews;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * The `approval` objects of one caller view's answers (DPA-21). `people` is true for the agent view alone, so the
 * approver's name, the work item and its link go only to a key that covers `mcp_agent`. Nothing is read while the
 * feature is off (`views` then gives null).
 */
record Approvals( Supplier< ApprovalViews > views, boolean people ) {

    static final Approvals NONE = new Approvals( () -> null, false );

    /*
     * Every lookup is by page name, never by the canonical id an answer carries: a copy that keeps another page's
     * id is a page of its own, and that page's approval shown on it would tell its reader about a page they may
     * not be allowed to see. The body-state row, and so the approval, stays under the name of the page it is of.
     */

    /** By page name, without `changed`: for listings. */
    Map< String, Map< String, Object > > listed( final Collection< String > slugs ) {
        return bySlug( slugs, Set.of() );
    }

    /** By page name, naming what changed: for where every page's text goes with the answer. */
    Map< String, Map< String, Object > > withText( final Collection< String > slugs ) {
        return bySlug( slugs, Set.copyOf( slugs ) );
    }

    /** By page name; only the pages in {@code withText}, whose text goes with the answer, name what changed. */
    Map< String, Map< String, Object > > bySlug( final Collection< String > slugs, final Set< String > withText ) {
        final ApprovalViews read = views.get();
        return read == null ? Map.of() : read.bySlug( slugs, withText, people );
    }

    /** For retrieval hits: only a page that brings chunk text names what changed. */
    Map< String, Map< String, Object > > forRetrieved( final List< RetrievedPage > pages ) {
        return bySlug( pages.stream().map( RetrievedPage::name ).toList(), pages.stream()
                .filter( p -> !p.contributingChunks().isEmpty() ).map( RetrievedPage::name )
                .collect( Collectors.toSet() ) );
    }
}
