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

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Optional;

/**
 * Applies {@link SectionExpansion} to the sections of one bundle, one chunk lookup per section. The first failed
 * lookup ends the lookups for that bundle: the remaining sections are served as the passages that matched.
 */
final class WholeSections {

    private static final Logger LOG = LogManager.getLogger( WholeSections.class );

    private final SectionExpansion expansion;
    private final SectionCandidateSource source;
    private final SectionCandidates candidates;
    private boolean lookupFailed;

    WholeSections( final SectionExpansion expansion, final SectionCandidateSource source,
                   final SectionCandidates candidates ) {
        this.expansion = expansion;
        this.source = source;
        this.candidates = candidates;
    }

    /**
     * The section's stored text: whole when it fits the budget, else what is known to have matched. Empty when the
     * source did not record which chunks matched (page-gated retrieval), so that nothing can be looked up.
     */
    Optional< SectionExpansion.Served > of( final CandidateSection cs ) {
        final var pooled = candidates.pooled( new SectionKey( cs.slug(), cs.headingPath() ) );
        if ( pooled.isEmpty() ) {
            return Optional.empty();
        }
        if ( !lookupFailed ) {
            try {
                return Optional.of( expansion.expand( cs, pooled, source.sectionChunks( cs.slug(), cs.headingPath() ) ) );
            } catch ( final RuntimeException e ) {
                lookupFailed = true;
                LOG.warn( "Whole-section lookup failed for '{}' {}; serving matched passages for the rest of this bundle: {}",
                    cs.slug(), cs.headingPath(), e.getMessage(), e );
            }
        }
        return Optional.of( new SectionExpansion.Served( cs.text(), false ) );
    }
}
