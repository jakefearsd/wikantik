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
package com.wikantik.auth.acl;

import com.vladsch.flexmark.ast.Code;
import com.vladsch.flexmark.ast.FencedCodeBlock;
import com.vladsch.flexmark.ast.IndentedCodeBlock;
import com.vladsch.flexmark.parser.Parser;
import com.wikantik.parser.markdown.FlexmarkParsers;
import com.vladsch.flexmark.util.ast.Document;
import com.vladsch.flexmark.util.ast.Node;
import com.vladsch.flexmark.util.sequence.BasedSequence;
import com.wikantik.parser.markdown.BudgetedText;
import com.wikantik.parser.markdown.NestingGuard;
import com.wikantik.parser.markdown.RenderPathAccessRules;
import com.wikantik.util.AclDirectiveScanner;
import com.wikantik.util.OffsetRanges;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.List;

/**
 * The text scan's reading of a page text — which {@code [{ALLOW …}]} spans the wiki enforced up to 2.5.5: the ones
 * {@link AclDirectiveScanner} finds (linear time, match for match what {@link DefaultAclManager#ACL_PATTERN} finds) that
 * do not start inside a Markdown code span or code block, code being located by a vanilla CommonMark parse of the whole
 * text, frontmatter included.
 *
 * <p>It no longer decides enforcement — {@link AccessRules} does — but stays in use: {@link AccessRules} accepts a span
 * as a rule only where this reading and the render path's agree on it, {@link AclDirectiveText} hides at least these
 * spans from readers who may not edit, and the access-rule audit reports what this reading enforced.
 */
final class EnforcedAclDirectives {

    private static final Logger LOG = LogManager.getLogger( EnforcedAclDirectives.class );

    /**
     * Vanilla CommonMark parser used solely to locate Markdown code spans and
     * code blocks when scanning for ACL directives. A bare parse (no rendering,
     * no custom extensions) is far cheaper than a full page render and is all we
     * need to tell a real {@code [{ALLOW …}]} rule apart from one shown as an
     * example inside backticks or a fenced block. Flexmark {@link Parser}
     * instances are immutable and safe to reuse across threads.
     */
    private static final Parser CODE_REGION_PARSER = FlexmarkParsers.builder().build();

    /**
     * Most markers one line may stack before its code regions are not looked for. Interpreted (before the JIT has
     * compiled it) the vanilla parse on a 1 MB request stack overflows near 1,100 stacked list markers ({@code "- "}),
     * 1,430 ordered ones and 2,860 quotes; compiled, deeper. Below the bound the parse succeeds with half the stack left
     * for the request's own frames, so a page reads the same cold or warm; above it the page locks, cold or warm.
     */
    static final int MAX_CODE_REGION_MARKERS = 500;

    private EnforcedAclDirectives() {
    }

    /**
     * The enforced directive strings in {@code pageText}, in document order.
     *
     * @param pageText the raw page source (may be {@code null})
     * @return the matched directive strings outside code, never {@code null}
     */
    static List< String > directives( final String pageText ) {
        final List< String > directives = new ArrayList<>();
        for ( final AclDirectiveScanner.Span span : spans( pageText ) ) {
            directives.add( pageText.substring( span.start(), span.end() ) );
        }
        return directives;
    }

    /**
     * The enforced directives with their offsets. The parse that locates code is only paid for when the scan finds a
     * candidate at all, so text with no directive-shaped span is never parsed as Markdown.
     *
     * @param pageText the raw page source (may be {@code null})
     * @return the enforced spans in document order, never {@code null}
     */
    static List< AclDirectiveScanner.Span > spans( final String pageText ) {
        if ( pageText == null || pageText.isEmpty() ) {
            return List.of();
        }
        final List< AclDirectiveScanner.Span > candidates = AclDirectiveScanner.findAll( pageText, false );
        if ( candidates.isEmpty() ) {
            return List.of();
        }
        final OffsetRanges code = OffsetRanges.of( codeRegions( pageText ) );
        final List< AclDirectiveScanner.Span > enforced = new ArrayList<>( candidates.size() );
        for ( final AclDirectiveScanner.Span candidate : candidates ) {
            if ( !code.contains( candidate.start() ) ) {
                enforced.add( candidate );
            }
        }
        return enforced;
    }

    /**
     * Where the text scan sees code in one text — what keeps a {@code DENY} in a frontmatter value's backticks literal —
     * parsed on the first question only, so a text that asks none pays no parse.
     */
    static final class CodeRegions {
        private final String text;
        private OffsetRanges ranges;

        CodeRegions( final String text ) {
            this.text = text;
        }

        /** Whether {@code offset} is inside a code span or code block of the text. */
        boolean contains( final int offset ) {
            if ( ranges == null ) {
                try {
                    ranges = OffsetRanges.of( codeRegions( text ) );
                } catch ( final RenderPathAccessRules.Unreadable e ) {
                    // Nothing can be told to be code: fail closed (a directive-shaped span is then not an example)
                    LOG.debug( "The code regions of a text of {} characters cannot be found; none of it counts as code: {}",
                            text.length(), e.getMessage() );
                    ranges = OffsetRanges.of( List.of() );
                }
            }
            return ranges.contains( offset );
        }
    }

    /**
     * Computes the source-offset ranges {@code [start, end)} of every inline
     * code span and code block in {@code text}, by parsing it as CommonMark and
     * collecting {@link Code}, {@link FencedCodeBlock} and
     * {@link IndentedCodeBlock} node spans. Unhandled node types are descended
     * into automatically by {@link NodeVisitor}, so code nested anywhere in the
     * document is captured.
     */
    private static List< int[] > codeRegions( final String text ) {
        final List< int[] > ranges = new ArrayList<>();
        // Fail closed, never with a raw StackOverflowError: a text nested beyond what a parse and a walk can bear cannot be
        // read for its code regions, so the rules in it cannot be told from examples, and the page locks (on read) or the
        // save is refused (on write), as for any other unreadable text. The bound is what the parse bears, not the
        // renderer's: a 150-character ">>>…" divider parses easily and its page keeps its rules.
        if ( NestingGuard.tooDeep( text, MAX_CODE_REGION_MARKERS ) ) {
            throw RenderPathAccessRules.unreadable( "its block nesting is too deep to find the code in", null );
        }
        try {
            final BudgetedText budgeted = BudgetedText.of( text, BudgetedText.budgetFor( text.length() ) );
            final Document doc = CODE_REGION_PARSER.parse( BasedSequence.of( budgeted ) );
            budgeted.disarm();
            // iterative: a recursive NodeVisitor would recurse once per nesting level
            for ( final Node n : doc.getDescendants() ) {
                if ( n instanceof Code || n instanceof FencedCodeBlock || n instanceof IndentedCodeBlock ) {
                    ranges.add( new int[]{ n.getStartOffset(), n.getEndOffset() } );
                }
            }
        } catch ( final RuntimeException | StackOverflowError e ) {
            throw RenderPathAccessRules.unreadable( "its code regions could not be found: " + e, e );
        }
        return ranges;
    }
}
