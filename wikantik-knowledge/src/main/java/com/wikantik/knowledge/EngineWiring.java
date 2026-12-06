/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package com.wikantik.knowledge;

import com.wikantik.api.core.Engine;
import com.wikantik.api.pagegraph.PageDescriptor;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.wikantik.pagegraph.subsystem.PageGraphSubsystemBridge;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Engine-dependent wiring helpers of {@link DefaultContextRetrievalService}: the optional ontology query expansion
 * and the structural-index inline-tag lookup. Stateless; each helper degrades to "absent" rather than failing.
 */
final class EngineWiring {

    private static final Logger LOG = LogManager.getLogger( DefaultContextRetrievalService.class );

    private EngineWiring() { }

    /**
     * Page name to the structural index's inline tags; empty when the index is absent, does not hold the page, or holds a
     * different page under the same canonical id. The first non-null index is memoised (a null is never cached: the index
     * can wire after this service is built), so the bridge is not re-resolved per page.
     */
    static Function< String, Optional< List< String > > > indexedInlineTags(
            final Supplier< StructuralIndexService > indexSupplier ) {
        final AtomicReference< StructuralIndexService > memo = new AtomicReference<>();
        return name -> {
            StructuralIndexService index = memo.get();
            if ( index == null ) {
                index = indexSupplier.get();
                if ( index == null ) {
                    return Optional.empty();
                }
                memo.set( index );
            }
            final StructuralIndexService idx = index;
            return idx.resolveCanonicalIdFromSlug( name ).flatMap( idx::getByCanonicalId )
                    .filter( d -> name.equals( d.slug() ) )
                    .map( PageDescriptor::inlineTags );
        };
    }

    static Function< String, Optional< List< String > > > indexedInlineTags( final Engine engine ) {
        if ( engine == null ) {
            return name -> Optional.empty();
        }
        return indexedInlineTags( () -> PageGraphSubsystemBridge.fromLegacyEngine( engine ).structuralIndexService() );
    }

    /**
     * Builds the ontology query-expansion service, but only when
     * {@code wikantik.search.ontologyExpansion.enabled=true} and the materialized
     * ontology is available. Returns {@code null} otherwise (the default — no expansion).
     */
    static com.wikantik.api.ontology.OntologyQueryService ontologyQueryFor( final Engine engine ) {
        final java.util.Properties props = engine.getWikiProperties();
        final boolean enabled = props != null && Boolean.parseBoolean(
            props.getProperty( "wikantik.search.ontologyExpansion.enabled", "false" ) );
        if ( !enabled ) {
            return null;
        }
        final com.wikantik.ontology.runtime.OntologyRebuildCoordinator coord =
            com.wikantik.pagegraph.subsystem.PageGraphSubsystemBridge
                .fromLegacyEngine( engine ).ontologyRebuildCoordinator();
        if ( coord == null || coord.modelManager() == null ) {
            return null;
        }
        return new com.wikantik.ontology.JenaOntologyQueryService( coord.modelManager() );
    }

    /** Appends ontology-derived expansion terms to the query when the service is present. */
    static String expandWithOntology( final com.wikantik.api.ontology.OntologyQueryService ontologyQuery, final String q ) {
        if ( ontologyQuery == null || q == null ) {
            return q;
        }
        final java.util.List< String > extra = ontologyQuery.expandQuery( q );
        if ( extra.isEmpty() ) {
            return q;
        }
        LOG.debug( "ontology expansion added {} term(s) to the query", extra.size() );
        return q + " " + String.join( " ", extra );
    }
}
