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

import com.wikantik.search.hybrid.ScoredChunk;

import java.util.List;
import java.util.function.Predicate;

/** Applies a page predicate to ranked chunks before a source fuses, truncates or reports similarity. */
final class PageScope {

    private PageScope() { }

    /** The chunks whose page {@code pageFilter} accepts, in order; {@code null} keeps every chunk. */
    static List< ScoredChunk > chunksIn( final List< ScoredChunk > chunks, final Predicate< String > pageFilter ) {
        return pageFilter == null ? chunks : chunks.stream().filter( c -> pageFilter.test( c.pageName() ) ).toList();
    }

    /**
     * The best dense cosine among {@code scoped}; {@code 0.0} (a dense signal, nothing in scope) when a filter emptied
     * a non-empty {@code unfiltered} ranking; {@code -1.0} (no dense signal) otherwise.
     */
    static double topSimilarity( final List< ScoredChunk > unfiltered, final List< ScoredChunk > scoped,
                                 final Predicate< String > pageFilter ) {
        if ( !scoped.isEmpty() ) return scoped.stream().mapToDouble( ScoredChunk::score ).max().orElse( -1.0 );
        return pageFilter != null && !unfiltered.isEmpty() ? 0.0 : -1.0;
    }
}
