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
package com.wikantik.knowledge.agent;

import com.wikantik.api.agent.McpToolHint;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Builds {@link McpToolHint} entries for the {@code /for-agent} projection. If
 * the page authors {@code mcp_tool_hints:} in frontmatter, those entries are
 * surfaced verbatim (after a per-entry well-formedness check). Otherwise a
 * small set of synthesised hints is generated from the page's tags and
 * cluster, pointing agents at the most likely useful tools on
 * {@code /knowledge-mcp}.
 */
public final class McpToolHintsResolver {


    public static final int MAX_HINTS = 5;

    /**
     * Authored hints win outright; synthesised hints are used only when the frontmatter yields no
     * well-formed entry (absent key, non-list value, or every entry malformed).
     */
    public List< McpToolHint > resolve(
            final Map< String, Object > frontmatter,
            final List< String > tags,
            final String cluster ) {
        final List< McpToolHint > authored = fromFrontmatter( frontmatter );
        if ( !authored.isEmpty() ) {
            return authored;
        }
        return synthesise( tags, cluster );
    }

    /** Well-formed {@code mcp_tool_hints} entries (both {@code tool} and {@code when} non-blank), capped at {@link #MAX_HINTS}. */
    private static List< McpToolHint > fromFrontmatter( final Map< String, Object > frontmatter ) {
        if ( frontmatter == null || !( frontmatter.get( "mcp_tool_hints" ) instanceof List< ? > list ) ) {
            return List.of();
        }
        final List< McpToolHint > out = new ArrayList<>();
        for ( final Object o : list ) {
            final McpToolHint hint = parseEntry( o );
            if ( hint == null ) continue;
            out.add( hint );
            if ( out.size() >= MAX_HINTS ) break;
        }
        return List.copyOf( out );
    }

    /** One authored entry as a hint, or {@code null} if it is not a map with non-blank {@code tool} and {@code when}. */
    private static McpToolHint parseEntry( final Object entry ) {
        if ( !( entry instanceof Map< ?, ? > m ) ) return null;
        final Object tool = m.get( "tool" );
        final Object when = m.get( "when" );
        if ( tool == null || when == null ) return null;
        final String t = tool.toString().trim();
        final String w = when.toString().trim();
        if ( t.isEmpty() || w.isEmpty() ) return null;
        return new McpToolHint( t, w );
    }

    /** Fallback hints: a retrieval pointer from the tags, then a cluster enumeration, in that order. */
    private static List< McpToolHint > synthesise( final List< String > tags, final String cluster ) {
        final List< McpToolHint > out = new ArrayList<>();
        if ( tags != null && !tags.isEmpty() ) {
            out.add( new McpToolHint(
                    "/knowledge-mcp/retrieve_context",
                    "Find pages and sections on this page's topic — tags: " + String.join( ", ", tags ) ) );
        }
        if ( cluster != null && !cluster.isBlank() ) {
            out.add( new McpToolHint(
                    "/knowledge-mcp/list_pages_by_filter",
                    "Enumerate other pages in cluster '" + cluster + "'" ) );
        }
        return List.copyOf( out );
    }
}
