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

import com.wikantik.api.pagegraph.ClusterPath;
import com.wikantik.api.pagegraph.ClusterSummary;
import com.wikantik.api.pagegraph.PageDescriptor;
import com.wikantik.api.pagegraph.StructuralIndexService;

import com.wikantik.api.bundle.BundleSection;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Cluster questions an MCP tool asks about slugs, answered from the structural index: which cluster names exist,
 * which clusters a page belongs to, and whether a page falls under a requested cluster. Every comparison of cluster
 * paths goes through {@link ClusterPath}, never {@code startsWith}.
 */
final class ClusterLookup {

    private final StructuralIndexService index;

    ClusterLookup( final StructuralIndexService index ) {
        this.index = index;
    }

    /** True when {@code requested} is a known cluster, or the parent of a known sub-cluster. */
    boolean isKnown( final String requested ) {
        for ( final ClusterSummary c : index.listClusters() ) {
            if ( ClusterPath.isSelfOrDescendant( c.name(), requested ) ) {
                return true;
            }
        }
        return false;
    }

    /** Every page's cluster memberships by slug, primary first; one sitemap read. */
    Map< String, List< String > > membershipsBySlug() {
        final Map< String, List< String > > out = new HashMap<>();
        for ( final PageDescriptor p : index.sitemap().pages() ) {
            out.put( p.slug(), p.clusters() );
        }
        return out;
    }

    /** True when any of {@code memberships} is one of {@code requested} or lies beneath one of them. */
    static boolean inAny( final List< String > memberships, final List< String > requested ) {
        if ( memberships == null ) {
            return false;
        }
        for ( final String m : memberships ) {
            for ( final String r : requested ) {
                if ( ClusterPath.isSelfOrDescendant( m, r ) ) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The distinct, trimmed, non-blank names in a raw tool argument; empty when absent. */
    static List< String > names( final List< ? > raw ) {
        if ( raw == null ) {
            return List.of();
        }
        final List< String > out = new ArrayList<>();
        for ( final Object o : raw ) {
            if ( o != null && !o.toString().isBlank() && !out.contains( o.toString().trim() ) ) {
                out.add( o.toString().trim() );
            }
        }
        return out;
    }

    /** The refusal for names that match no cluster, or null when every one is known. */
    String error( final List< String > clusters ) {
        final List< String > unknown = clusters.stream().filter( c -> !isKnown( c ) ).toList();
        return unknown.isEmpty() ? null
                : "unknown cluster: " + String.join( ", ", unknown ) + "; call list_clusters for the names";
    }

    /** Accepts a slug whose page lies in, or beneath, one of {@code clusters}; one sitemap read, taken now. */
    Predicate< String > scopePredicate( final List< String > clusters ) {
        final Map< String, List< String > > memberships = membershipsBySlug();
        final List< String > requested = List.copyOf( clusters );
        return slug -> inAny( memberships.get( slug ), requested );
    }

    /** The sections whose page lies in, or beneath, one of {@code clusters}. */
    List< BundleSection > scopeTo( final List< BundleSection > sections, final List< String > clusters ) {
        final Map< String, List< String > > memberships = membershipsBySlug();
        return sections.stream().filter( s -> inAny( memberships.get( s.slug() ), clusters ) ).toList();
    }
}
