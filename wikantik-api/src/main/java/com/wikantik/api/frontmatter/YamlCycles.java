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
package com.wikantik.api.frontmatter;

import java.util.Map;

/** Cycle detection over a parsed YAML graph (split out of {@link FrontmatterParser}). */
final class YamlCycles {

    private YamlCycles() {
    }

    /**
     * True when the parsed YAML graph contains itself ({@code a: &a [*a]}). SnakeYAML builds such a cycle happily, and
     * every recursive walker over frontmatter values would then overflow the stack.
     */
    static boolean isCyclic( final Object root ) {
        return isCyclic( root, java.util.Collections.newSetFromMap( new java.util.IdentityHashMap<>() ),
                java.util.Collections.newSetFromMap( new java.util.IdentityHashMap<>() ) );
    }

    private static boolean isCyclic( final Object node, final java.util.Set< Object > onPath,
                                     final java.util.Set< Object > done ) {
        final Iterable< ? > children;
        if ( node instanceof Map< ?, ? > m ) {
            children = m.values();
        } else if ( node instanceof Iterable< ? > it ) {
            children = it;
        } else {
            return false;
        }
        if ( done.contains( node ) ) {
            return false;
        }
        if ( !onPath.add( node ) ) {
            return true;
        }
        for ( final Object child : children ) {
            if ( isCyclic( child, onPath, done ) ) {
                return true;
            }
        }
        onPath.remove( node );
        done.add( node );
        return false;
    }
}
