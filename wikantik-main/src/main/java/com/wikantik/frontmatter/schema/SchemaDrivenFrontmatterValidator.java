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
import com.wikantik.api.frontmatter.schema.FrontmatterSchema;
import com.wikantik.api.frontmatter.schema.Severity;
import com.wikantik.knowledge.agent.FrontmatterRunbookValidator;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * Validates parsed frontmatter against the server-authoritative {@link FrontmatterSchema}, returning
 * field-addressable {@link FieldViolation}s. Pure function — the same instance backs the save filter,
 * the {@code /api/frontmatter/validate} dry-run, and the MCP write tools, so all surfaces enforce one
 * rule set. The genuinely procedural {@code runbook:} block is delegated to
 * {@link FrontmatterRunbookValidator}; its issues are mapped into the same channel.
 *
 * <p>See {@code docs/superpowers/specs/2026-06-08-structured-page-curation-design.md} §4.3.</p>
 */
public final class SchemaDrivenFrontmatterValidator {

    private final FrontmatterSchema schema;

    /** Expands live-value tokens in a summary so its length is judged as readers see it; identity when absent. */
    private final UnaryOperator< String > summaryExpander;

    public SchemaDrivenFrontmatterValidator( final FrontmatterSchema schema ) {
        this( schema, null );
    }

    /** @param summaryExpander measures the expanded summary for the length warning; {@code null} means identity */
    public SchemaDrivenFrontmatterValidator( final FrontmatterSchema schema,
                                             final UnaryOperator< String > summaryExpander ) {
        this.schema = schema;
        this.summaryExpander = LiveValueFieldChecks.orIdentity( summaryExpander );
    }

    public List< FieldViolation > validate( final Map< String, Object > metadata, final ValidationCtx ctx ) {
        final List< FieldViolation > out = new ArrayList<>();
        if ( metadata == null ) {
            return out;
        }
        for ( final FieldSpec spec : schema.fields() ) {
            final Object raw = metadata.get( spec.key() );
            switch ( spec.widget() ) {
                case ENUM -> EnumFieldValidator.validate( spec, raw, ctx, out );
                case TEXT, TEXTAREA -> {
                    if ( "cluster".equals( spec.key() ) ) {
                        // cluster: is the one TEXT field that may be YAML-multi-valued
                        // (ClusterDeclarationDesign Phase 5) — it needs its own entry-aware path
                        // rather than validateText's raw.toString(), which would stringify a list.
                        ClusterFieldValidator.validate( spec, metadata, ctx, out );
                    } else {
                        validateText( spec, raw, ctx, out );
                    }
                }
                case DATE -> DateFieldValidator.validate( spec, raw, out, false );
                case DATETIME -> DateFieldValidator.validate( spec, raw, out, true );
                case TAGS -> TagAndRefFieldValidator.validateTags( spec, raw, out );
                case STRING_LIST -> StringListFieldValidator.validate( spec, raw, out );
                case PAGE_REFS -> TagAndRefFieldValidator.validatePageRefs( spec, raw, ctx, out );
                case RUNBOOK_BLOCK -> validateRunbook( metadata, ctx, out );
                default -> { /* TRISTATE, READONLY: no value constraints */ }
            }
            if ( "verified_by".equals( spec.key() ) ) {
                validateVerifiedBy( raw, ctx, out );
            }
        }
        LiveValueFieldChecks.check( metadata, out );
        return out;
    }

    private void validateText( final FieldSpec spec, final Object raw, final ValidationCtx ctx,
                                final List< FieldViolation > out ) {
        if ( raw == null ) {
            return;
        }
        final String val = raw.toString();
        if ( spec.minLen() != null || spec.maxLen() != null ) {
            final int len = measured( spec, val ).trim().length();
            final boolean tooShort = spec.minLen() != null && len < spec.minLen();
            final boolean tooLong = spec.maxLen() != null && len > spec.maxLen();
            if ( tooShort || tooLong ) {
                out.add( FieldViolation.of( spec.key(), Severity.WARNING, spec.key() + ".length",
                        "'" + spec.key() + "' should be " + spec.minLen() + "–" + spec.maxLen()
                                + " characters (is " + len + ")." ) );
            }
        }
        SlugPatternCheck.check( spec, val, out );
    }

    /** The text a length rule applies to: the expanded form for {@code summary}, else the raw value. */
    private String measured( final FieldSpec spec, final String val ) {
        return LiveValueFieldChecks.measured( summaryExpander, spec.key(), val );
    }

    private void validateVerifiedBy( final Object raw, final ValidationCtx ctx,
                                     final List< FieldViolation > out ) {
        if ( raw == null ) {
            return;
        }
        final String val = raw.toString().trim();
        if ( !val.isEmpty() && !ctx.isTrustedAuthor().test( val ) ) {
            out.add( FieldViolation.of( "verified_by", Severity.WARNING, "verified_by.untrusted",
                    "verified_by '" + val + "' is not a recognized trusted author; "
                            + "verification confidence may be reduced." ) );
        }
    }

    private void validateRunbook( final Map< String, Object > metadata, final ValidationCtx ctx,
                                  final List< FieldViolation > out ) {
        final FrontmatterRunbookValidator.Result r =
                FrontmatterRunbookValidator.validate( metadata, ctx.pageResolves(), ctx.pageResolves() );
        for ( final FrontmatterRunbookValidator.Issue issue : r.issues() ) {
            out.add( new FieldViolation( runbookField( issue.kind() ), Severity.ERROR,
                    "runbook." + issue.kind().name().toLowerCase( Locale.ROOT ), issue.detail(), null ) );
        }
    }

    private static String runbookField( final FrontmatterRunbookValidator.IssueKind kind ) {
        return switch ( kind ) {
            case WHEN_TO_USE_EMPTY -> "runbook.when_to_use";
            case STEPS_TOO_FEW -> "runbook.steps";
            case PITFALLS_EMPTY -> "runbook.pitfalls";
            case RELATED_TOOL_INVALID -> "runbook.related_tools";
            case REFERENCE_UNRESOLVABLE -> "runbook.references";
            case MISSING_BLOCK, MALFORMED_BLOCK -> "runbook";
        };
    }
}
