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

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.error.YAMLException;

import java.util.Map;

/**
 * Parses YAML frontmatter from wiki page text. Frontmatter is delimited by {@code ---}
 * markers at the very start of the page text. Handles both LF and CRLF line endings
 * (JSPWiki normalizes stored text to CRLF).
 */
public final class FrontmatterParser {

    private static final Logger LOG = LogManager.getLogger( FrontmatterParser.class );

    private FrontmatterParser() {
    }

    /** Hardened SnakeYAML loader options — bounds frontmatter input against
     *  YAML-bomb / billion-laughs DoS. Applied to every parser instance. */
    private static LoaderOptions hardenedLoaderOptions() {
        final LoaderOptions opts = new LoaderOptions();
        opts.setMaxAliasesForCollections( 50 );      // anchor/alias expansion fan-out cap
        opts.setNestingDepthLimit( 50 );             // structure nesting cap
        opts.setCodePointLimit( 1024 * 1024 );       // 1 MB per frontmatter block
        opts.setAllowDuplicateKeys( false );         // duplicate keys are caller errors
        return opts;
    }

    /**
     * Hardened SnakeYAML parser, reused per thread. Constructing a {@code Yaml}
     * builds a {@code Resolver} that compiles ~10 regex {@code Pattern}s plus the
     * {@code LoaderOptions} — non-trivial allocation + CPU that, before this, ran
     * on every frontmatter parse and dominated the retrieval path (the context
     * retriever re-parses every candidate page's frontmatter per query). A
     * {@code Yaml} is not thread-safe, but is safe to reuse for sequential
     * {@code load()} calls on a single thread, so a {@link ThreadLocal} removes
     * the per-parse construction without sharing mutable parser state across
     * worker threads. Mirrors the per-thread {@code Collator} pattern used to
     * de-contend {@code PrincipalComparator}.
     */
    private static final ThreadLocal< Yaml > HARDENED_YAML =
        ThreadLocal.withInitial( () -> new Yaml( hardenedLoaderOptions() ) );

    /**
     * Parses a page text that may contain YAML frontmatter. Never throws: text with no closed block, a YAML error, a
     * self-referencing alias, or a block that is not a mapping all give empty metadata (the error cases are logged at WARN),
     * and the body is then the whole text for the first case and the text after the block for the others.
     *
     * @param text the raw page text (may be null)
     * @return a ParsedPage with an immutable metadata map and the body text; the body is never null
     */
    public static ParsedPage parse( final String text ) {
        if ( text == null || text.isEmpty() ) {
            return new ParsedPage( Map.of(), text == null ? "" : text );
        }

        return switch ( FrontmatterSplit.split( text ) ) {
            case FrontmatterSplit.NoFrontmatter() -> new ParsedPage( Map.of(), text );
            case FrontmatterSplit.Unclosed() -> new ParsedPage( Map.of(), text );
            case FrontmatterSplit.EmptyBlock( String body ) -> parseYaml( "", body );
            case FrontmatterSplit.Block( String yamlBlock, String body ) -> parseYaml( yamlBlock, body );
        };
    }

    /**
     * Where the body {@link #parse(String)} returns begins in {@code text} — {@code 0} when there is no closed
     * frontmatter block — without loading any YAML. The body is always the suffix of the text from this offset.
     *
     * @param text the raw page text (may be null)
     * @return the offset of the body; {@code 0} for {@code null}, empty text or text without a frontmatter block
     */
    public static int bodyOffset( final String text ) {
        // split() needs no special case for "": it finds no opening delimiter there
        return text == null ? 0 : FrontmatterSplit.split( text ).bodyOffset( text );
    }

    @SuppressWarnings( "unchecked" )
    private static ParsedPage parseYaml( final String yamlBlock, final String body ) {
        if ( yamlBlock.isBlank() ) {
            return new ParsedPage( Map.of(), body );
        }

        try {
            final Yaml yaml = HARDENED_YAML.get();
            final Object parsed = yaml.load( yamlBlock );
            if ( YamlCycles.isCyclic( parsed ) ) {
                LOG.warn( "Ignoring YAML frontmatter with a self-referencing alias" );
                return new ParsedPage( Map.of(), body );
            }
            if ( parsed instanceof Map ) {
                return new ParsedPage( Map.copyOf( ( Map< String, Object > ) parsed ), body );
            }
            return new ParsedPage( Map.of(), body );
        } catch ( final MarkedYAMLException e ) {
            final int line = e.getProblemMark() != null ? e.getProblemMark().getLine() + 1 : -1;
            final int column = e.getProblemMark() != null ? e.getProblemMark().getColumn() + 1 : -1;
            // Including line/column in the relaxed log so operators can locate the
            // offending page without enabling DEBUG. First-line excerpt of the YAML
            // block is the cheapest proxy for "which page" — typically the page's
            // title field — when callers don't pass a context label.
            final String firstLine = yamlBlock.lines().findFirst().orElse( "" ).strip();
            LOG.warn( "Failed to parse YAML frontmatter at line {} col {} (near \"{}\"): {}",
                    line, column, firstLine, e.getMessage() );
            return new ParsedPage( Map.of(), body );
        } catch ( final Exception e ) {
            LOG.warn( "Failed to parse YAML frontmatter: {}", e.getMessage() );
            return new ParsedPage( Map.of(), body );
        }
    }

    /**
     * Strict variant of {@link #parse(String)} that throws {@link FrontmatterParseException}
     * when a {@code ---}-delimited block exists but the YAML inside fails to parse. Used by
     * MCP write tools and {@code FrontmatterValidationPageFilter} so authoring agents see
     * the YAML error (e.g. unquoted colon in a {@code title:}) rather than silently saving
     * a page with empty metadata.
     *
     * <p>Pages without a frontmatter block, or with empty {@code ---\n---\n} blocks, return
     * a {@link ParsedPage} with empty metadata — those are valid states, not parse errors.</p>
     *
     * @param text the raw page text (may be null)
     * @return the same result as {@link #parse(String)} for every input that parses
     * @throws FrontmatterParseException when the block is unclosed, the YAML is malformed, or an alias refers to itself
     *         (carries the SnakeYAML message and best-effort line/column, {@code -1} when unknown).
     */
    public static ParsedPage parseStrict( final String text ) throws FrontmatterParseException {
        if ( text == null || text.isEmpty() ) {
            return new ParsedPage( Map.of(), text == null ? "" : text );
        }

        final String yamlBlock;
        final String body;
        final FrontmatterSplit.SplitResult result = FrontmatterSplit.split( text );
        if ( result instanceof FrontmatterSplit.NoFrontmatter ) {
            return new ParsedPage( Map.of(), text );
        } else if ( result instanceof FrontmatterSplit.Unclosed ) {
            // Opened a block but never closed it. parse() falls back to "no frontmatter";
            // strict parsing flags this so the agent knows the closing --- is missing.
            throw new FrontmatterParseException(
                    "Frontmatter block opened with '---' but no closing '---' found before end of page.",
                    -1, -1 );
        } else if ( result instanceof FrontmatterSplit.EmptyBlock eb ) {
            // Empty frontmatter block — valid, no parsing to do.
            return new ParsedPage( Map.of(), eb.body() );
        } else {
            final FrontmatterSplit.Block block = ( FrontmatterSplit.Block ) result;
            yamlBlock = block.yamlBlock();
            body = block.body();
        }

        if ( yamlBlock.isBlank() ) {
            return new ParsedPage( Map.of(), body );
        }

        return loadStrict( yamlBlock, body );
    }

    /**
     * Loads {@code yamlBlock} through the hardened SnakeYAML parser and translates any
     * failure into {@link FrontmatterParseException}, carrying SnakeYAML's message and
     * best-effort line/column. Extracted from {@link #parseStrict(String)} so that method
     * stays a thin policy wrapper around {@link FrontmatterSplit#split(String)} + this load.
     */
    private static ParsedPage loadStrict( final String yamlBlock, final String body ) throws FrontmatterParseException {
        try {
            final Yaml yaml = HARDENED_YAML.get();
            final Object parsed = yaml.load( yamlBlock );
            if ( YamlCycles.isCyclic( parsed ) ) {
                throw new FrontmatterParseException(
                        "Frontmatter contains a self-referencing YAML alias (an anchor that contains itself).", -1, -1 );
            }
            if ( parsed instanceof Map ) {
                @SuppressWarnings( "unchecked" )
                final Map< String, Object > map = ( Map< String, Object > ) parsed;
                return new ParsedPage( Map.copyOf( map ), body );
            }
            // Non-map at top level (e.g. a bare scalar) — treat as empty metadata, not an error.
            return new ParsedPage( Map.of(), body );
        } catch ( final MarkedYAMLException e ) {
            // SnakeYAML's positioned error — pull line/column for the agent's message.
            final int line = e.getProblemMark() != null ? e.getProblemMark().getLine() + 1 : -1;
            final int column = e.getProblemMark() != null ? e.getProblemMark().getColumn() + 1 : -1;
            throw new FrontmatterParseException( e.getMessage(), line, column, e );
        } catch ( final YAMLException e ) {
            throw new FrontmatterParseException( e.getMessage(), -1, -1, e );
        }
    }
}
