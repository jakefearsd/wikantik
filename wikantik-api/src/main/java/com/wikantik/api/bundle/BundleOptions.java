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
package com.wikantik.api.bundle;

import java.util.function.Predicate;

/**
 * Per-request overrides for {@link BundleAssemblyService#assemble(String, BundleOptions)}.
 *
 * <p>{@code pageFilter} only narrows what retrieval may return: a candidate source that honours it applies it to
 * chunks before ranking and fusion truncation. The interface's default {@code assemble(query, options)} ignores it,
 * so a caller that must not leak out-of-filter pages still checks the sections it receives.</p>
 *
 * @param mode        retrieval strategy; {@code null} uses the service's default mode
 * @param maxSections cap on the number of sections returned; {@code null} uses the service's
 *                    configured cap. A caller that partitions or re-ranks the bundle itself (the
 *                    session briefing) asks for a larger candidate pool than a reader would see.
 * @param pageFilter  tests a page slug; only pages it accepts may contribute sections. {@code null} means no filter.
 * @param wholeSections false serves only the passage of each section that matched, for a caller that fits many
 *                      sections into a token budget (the session briefing); true leaves it to the service's setting.
 */
public record BundleOptions( RetrievalMode mode, Integer maxSections, Predicate< String > pageFilter,
                             boolean wholeSections ) {

    /** Options with whole sections. */
    public BundleOptions( final RetrievalMode mode, final Integer maxSections, final Predicate< String > pageFilter ) {
        this( mode, maxSections, pageFilter, true );
    }

    /** Options without a page filter. */
    public BundleOptions( final RetrievalMode mode, final Integer maxSections ) {
        this( mode, maxSections, null );
    }

    /** No overrides: behaves exactly like {@link BundleAssemblyService#assemble(String)}. */
    public static BundleOptions defaults() {
        return new BundleOptions( null, null );
    }
}
