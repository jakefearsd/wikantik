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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Validates {@code ENUM} frontmatter fields: open enums warn (at the context's severity) on a non-canonical
 * value, closed enums error on any token outside the canonical set. Split out of
 * {@link SchemaDrivenFrontmatterValidator}; messages, codes and violation order are unchanged.
 */
final class EnumFieldValidator {

    private EnumFieldValidator() {
    }

    static void validate( final FieldSpec spec, final Object raw,
                          final ValidationCtx ctx, final List< FieldViolation > out ) {
        if ( raw == null ) {
            return;
        }
        final String canon = String.join( ", ", spec.canonicalValues() );
        if ( spec.open() ) {
            final String val = raw.toString().trim();
            if ( val.isEmpty() || spec.canonicalValues().contains( val ) ) {
                return;
            }
            final String suggestion = spec.suggestionMap().get( val );
            final String msg = "`" + spec.key() + ": \"" + val + "\"` is not a canonical value for '"
                    + spec.key() + "'. Canonical values: " + canon
                    + ". Tolerated for now, but it will be rejected once the corpus is normalized."
                    + ( suggestion != null ? " Suggested replacement: `" + suggestion + "`." : "" );
            out.add( new FieldViolation( spec.key(), ctx.nonCanonicalEnumSeverity(),
                    spec.key() + ".noncanonical", msg, suggestion ) );
            return;
        }
        // Closed enum (e.g. audience): may be YAML-multi-valued (a list `[agents, humans]`, or a
        // pipe/comma string). SnakeYAML parses a list into a List, so check each token, not toString().
        final List< String > invalid = new ArrayList<>();
        for ( final String token : enumTokens( raw ) ) {
            if ( !spec.canonicalValues().contains( token ) ) {
                invalid.add( token );
            }
        }
        if ( !invalid.isEmpty() ) {
            out.add( FieldViolation.of( spec.key(), Severity.ERROR, spec.key() + ".enum.invalid",
                    "`" + spec.key() + "` has value(s) not allowed: " + invalid
                            + ". Allowed values: " + canon + "." ) );
        }
    }

    /** Splits a closed-enum value into lowercase tokens: a YAML list, or a pipe/comma-separated string. */
    private static List< String > enumTokens( final Object raw ) {
        final List< String > tokens = new ArrayList<>();
        if ( raw instanceof List< ? > list ) {
            for ( final Object o : list ) {
                if ( o != null ) {
                    final String t = o.toString().trim().toLowerCase( Locale.ROOT );
                    if ( !t.isEmpty() ) {
                        tokens.add( t );
                    }
                }
            }
        } else {
            for ( final String part : raw.toString().split( "[|,]" ) ) {
                final String t = part.trim().toLowerCase( Locale.ROOT );
                if ( !t.isEmpty() ) {
                    tokens.add( t );
                }
            }
        }
        return tokens;
    }
}
