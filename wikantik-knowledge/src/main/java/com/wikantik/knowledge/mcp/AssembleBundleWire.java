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
package com.wikantik.knowledge.mcp;

import com.wikantik.api.bundle.BundleSection;
import com.wikantik.api.bundle.CitationHandle;
import com.wikantik.api.bundle.ContextBundle;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The {@code assemble_bundle} response shape: plain maps and lists, which the MCP SDK serialises as structured content. */
final class AssembleBundleWire {

    private AssembleBundleWire() { }

    /** The MCP-only wire shape: the citation repeats nothing the section already says, and the span only when it differs. */
    static Map< String, Object > compact( final ContextBundle bundle, final List< String > clusters,
                                                  final int outOfScopeDropped ) {
        final Map< String, Object > out = new LinkedHashMap<>();
        out.put( "query", bundle.query() );
        final List< Map< String, Object > > sections = new ArrayList<>();
        for ( final BundleSection s : bundle.sections() ) {
            final Map< String, Object > m = new LinkedHashMap<>();
            m.put( "slug", s.slug() );
            m.put( "canonicalId", s.canonicalId() );
            m.put( "headingPath", s.headingPath() );
            m.put( "text", s.text() );
            m.put( "score", Math.round( s.score() * 1000.0 ) / 1000.0 );
            m.put( "url", s.url() );
            final CitationHandle c = s.citation();
            if ( c != null ) {
                final Map< String, Object > cit = new LinkedHashMap<>();
                cit.put( "version", c.version() );
                cit.put( "spanSha256", c.spanSha256() );
                if ( !s.text().equals( c.span() ) ) {
                    cit.put( "span", c.span() );
                }
                m.put( "citation", cit );
            }
            sections.add( m );
        }
        out.put( "sections", sections );
        out.put( "coverage", bundle.coverage() );
        if ( !clusters.isEmpty() ) {
            out.put( "scope", Map.of( "clusters", clusters, "outOfScopeDropped", outOfScopeDropped ) );
        }
        return out;
    }
}
