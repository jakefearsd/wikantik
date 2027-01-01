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
package com.wikantik.knowledge.briefing;

import com.wikantik.api.briefing.BriefingItem;
import com.wikantik.api.briefing.ContextBriefing;
import com.wikantik.api.bundle.BundleSection;

import java.util.LinkedHashSet;
import java.util.Set;

/** The pages a briefing names, and which of them it hands out text of. */
public final class BriefingPages {

    private BriefingPages() {
    }

    /** Every page of the sections and items, in their order. */
    public static Set< String > all( final ContextBriefing briefing ) {
        final Set< String > slugs = new LinkedHashSet<>();
        briefing.sections().forEach( s -> slugs.add( s.slug() ) );
        briefing.items().forEach( i -> slugs.add( i.slug() ) );
        return slugs;
    }

    /** The pages of the sections and of the items that carry their body; pointers are left out. */
    public static Set< String > withText( final ContextBriefing briefing ) {
        final Set< String > slugs = new LinkedHashSet<>();
        briefing.sections().stream().map( BundleSection::slug ).forEach( slugs::add );
        briefing.items().stream().filter( i -> i.content() != null ).map( BriefingItem::slug ).forEach( slugs::add );
        return slugs;
    }
}
