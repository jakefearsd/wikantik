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
package com.wikantik.knowledge.bundle;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Keeps at most {@code max} sections per page in the head of the list: a section whose page already has
 *  {@code max} sections ahead of it moves behind the others, keeping the original order within the head and
 *  within the overflow. Reorder-only; returns its input when the order would not change (nothing overflows, or one page only). */
final class PageCapSectionReranker implements SectionReranker {

    /** Sections per page kept in the head when the configured cap is below 1. */
    static final int DEFAULT_MAX = 3;

    private final int max;

    PageCapSectionReranker( final int max ) {
        this.max = max < 1 ? DEFAULT_MAX : max;
    }

    @Override
    public List< CandidateSection > rerank( final String query, final List< CandidateSection > sections ) {
        if ( sections == null ) {
            return List.of();
        }
        final Map< String, Integer > perPage = new HashMap<>();
        final List< CandidateSection > kept = new ArrayList<>( sections.size() );
        final List< CandidateSection > overflow = new ArrayList<>();
        for ( final CandidateSection s : sections ) {
            final int seen = perPage.merge( s.slug(), 1, Integer::sum );
            ( seen > max ? overflow : kept ).add( s );
        }
        if ( overflow.isEmpty() ) {
            return sections;
        }
        kept.addAll( overflow );
        return kept.equals( sections ) ? sections : kept;
    }
}
