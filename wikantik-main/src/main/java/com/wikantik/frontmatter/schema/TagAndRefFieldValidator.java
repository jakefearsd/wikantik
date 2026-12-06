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
package com.wikantik.frontmatter.schema;

import com.wikantik.api.frontmatter.schema.FieldSpec;
import com.wikantik.api.frontmatter.schema.FieldViolation;
import com.wikantik.api.frontmatter.schema.Severity;

import java.util.List;

/**
 * Validates list-valued {@code TAGS} (kebab-case) and {@code PAGE_REFS} (must resolve) frontmatter fields.
 * Advisory warnings only. Split out of {@link SchemaDrivenFrontmatterValidator}.
 */
final class TagAndRefFieldValidator {
    private static final String KEBAB = "^[a-z0-9]+(-[a-z0-9]+)*$";

    private TagAndRefFieldValidator() {
    }

    static void validateTags( final FieldSpec spec, final Object raw, final List< FieldViolation > out ) {
        if ( !( raw instanceof List< ? > list ) ) {
            return;
        }
        for ( final Object o : list ) {
            if ( o == null ) {
                continue;
            }
            final String t = o.toString().trim();
            if ( !t.isEmpty() && !t.matches( KEBAB ) ) {
                out.add( FieldViolation.of( spec.key(), Severity.WARNING, "tags.kebab",
                        "tag '" + t + "' is not lowercase kebab-case (e.g. 'graph-theory')." ) );
            }
        }
    }

    static void validatePageRefs( final FieldSpec spec, final Object raw,
                                   final ValidationCtx ctx, final List< FieldViolation > out ) {
        if ( !( raw instanceof List< ? > list ) ) {
            return;
        }
        for ( final Object o : list ) {
            if ( o == null ) {
                continue;
            }
            final String ref = o.toString().trim();
            if ( !ref.isEmpty() && !ctx.pageResolves().test( ref ) ) {
                out.add( FieldViolation.of( spec.key(), Severity.WARNING, "related.unresolved",
                        "related page '" + ref + "' does not resolve to an existing page." ) );
            }
        }
    }
}
