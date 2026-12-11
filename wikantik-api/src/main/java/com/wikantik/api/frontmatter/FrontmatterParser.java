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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses YAML frontmatter from wiki page text. Frontmatter is delimited by {@code ---}
 * markers at the very start of the page text. Handles both LF and CRLF line endings
 * (JSPWiki normalizes stored text to CRLF).
 */
public final class FrontmatterParser {

    private static final Logger LOG = LogManager.getLogger( FrontmatterParser.class );

    /** Matches the opening --- followed by a newline (LF or CRLF). */
    private static final Pattern OPENING = Pattern.compile( "\\A---\\r?\\n" );

    /** Matches the closing delimiter on its own line. */
    private static final Pattern CLOSING = Pattern.compile( "\\r?\\n---\\r?\\n" );

    private FrontmatterParser() {
    }

    /**
     * Outcome of splitting page text into a frontmatter YAML block plus body, without any
     * YAML loading or error policy applied. {@link #parse(String)} and {@link #parseStrict(String)}
     * share this delimiter-scanning algorithm and diverge only in how they react to each outcome.
     */
    private sealed interface SplitResult permits NoFrontmatter, EmptyBlock, Unclosed, Block {
        /** Where the body begins in {@code text}, the text this result was split from. */
        default int bodyOffset( final String text ) {
            return 0;
        }
    }

    /** No opening {@code ---} delimiter at all, or an opened-but-unclosed block that couldn't
     *  even be salvaged by the no-trailing-newline tolerance (the geometrically degenerate case
     *  where the salvaged body would start before the YAML block does). Callers treat the whole
     *  original text as the body. */
    private record NoFrontmatter() implements SplitResult {
    }

    /** Opening {@code ---} immediately followed by closing {@code ---} — a zero-content block. */
    private record EmptyBlock( String body ) implements SplitResult {
        @Override
        public int bodyOffset( final String text ) {
            return text.length() - body.length();
        }
    }

    /** Opened with {@code ---} but never closed, and the text does not end with a bare
     *  (no-trailing-newline) {@code ---} that could be salvaged as the closing delimiter. */
    private record Unclosed() implements SplitResult {
    }

    /** A YAML block (possibly blank) with its trailing body, either delimited normally or
     *  salvaged from a trailing {@code ---} with no newline after it. */
    private record Block( String yamlBlock, String body ) implements SplitResult {
        @Override
        public int bodyOffset( final String text ) {
            return text.length() - body.length();
        }
    }

    /**
     * Length of a closing {@code ---} delimiter sitting immediately at {@code from}
     * (the empty-frontmatter case), or 0 if there is none.
     *
     * <p>Checked with {@link String#startsWith(String, int)} rather than a regex over
     * {@code text.substring(from)}: that substring copied the ENTIRE remaining page body
     * on every call, for every page, just to test four characters — and then discarded
     * it. It measured as a top allocator under load (2026-08-25 campaign).</p>
     */
    private static int immediateClosingLength( final String text, final int from ) {
        if ( text.startsWith( "---\n", from ) ) {
            return 4;
        }
        if ( text.startsWith( "---\r\n", from ) ) {
            return 5;
        }
        return 0;
    }

    /**
     * Scans {@code text} for a {@code ---}-delimited frontmatter block and splits it into a YAML
     * block plus body, applying no error policy. Callers ({@link #parse(String)} and
     * {@link #parseStrict(String)}) turn the outcome into a {@link ParsedPage} or an exception
     * according to their own tolerance for malformed input. {@code text} must be non-null and
     * non-empty — callers handle that case before calling this method.
     */
    private static SplitResult split( final String text ) {
        final Matcher openMatcher = OPENING.matcher( text );
        if ( !openMatcher.find() ) {
            return new NoFrontmatter();
        }

        final int yamlStart = openMatcher.end(); // position right after "---\n" or "---\r\n"

        // Check for empty frontmatter: closing --- immediately follows opening ---
        final int immediateLen = immediateClosingLength( text, yamlStart );
        if ( immediateLen > 0 ) {
            return new EmptyBlock( text.substring( yamlStart + immediateLen ) );
        }

        final Matcher closeMatcher = CLOSING.matcher( text );
        if ( !closeMatcher.find( yamlStart ) ) {
            // No closing delimiter found — check if text ends with \n--- (no trailing newline)
            if ( text.endsWith( "\n---" ) || text.endsWith( "\r\n---" ) ) {
                final int lastDelim = text.lastIndexOf( "---" );
                // Walk back past optional \r
                int bodyEnd = lastDelim;
                if ( bodyEnd > 0 && text.charAt( bodyEnd - 1 ) == '\n' ) {
                    bodyEnd--;
                }
                if ( bodyEnd > 0 && text.charAt( bodyEnd - 1 ) == '\r' ) {
                    bodyEnd--;
                }
                if ( bodyEnd >= yamlStart ) {
                    return new Block( text.substring( yamlStart, bodyEnd ), "" );
                }
                return new NoFrontmatter();
            }
            return new Unclosed();
        }

        final String yamlBlock = text.substring( yamlStart, closeMatcher.start() );
        final String body = text.substring( closeMatcher.end() );
        return new Block( yamlBlock, body );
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
     * Parses a page text that may contain YAML frontmatter.
     *
     * @param text the raw page text (may be null)
     * @return a ParsedPage with metadata map and body text
     */
    public static ParsedPage parse( final String text ) {
        if ( text == null || text.isEmpty() ) {
            return new ParsedPage( Map.of(), text == null ? "" : text );
        }

        return switch ( split( text ) ) {
            case NoFrontmatter() -> new ParsedPage( Map.of(), text );
            case Unclosed() -> new ParsedPage( Map.of(), text );
            case EmptyBlock( String body ) -> parseYaml( "", body );
            case Block( String yamlBlock, String body ) -> parseYaml( yamlBlock, body );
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
        return text == null ? 0 : split( text ).bodyOffset( text );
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

    @SuppressWarnings( "unchecked" )
    private static ParsedPage parseYaml( final String yamlBlock, final String body ) {
        if ( yamlBlock.isBlank() ) {
            return new ParsedPage( Map.of(), body );
        }

        try {
            final Yaml yaml = HARDENED_YAML.get();
            final Object parsed = yaml.load( yamlBlock );
            if ( isCyclic( parsed ) ) {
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
     * @throws FrontmatterParseException when the YAML block is malformed (carries SnakeYAML
     *         message + best-effort line/column).
     */
    public static ParsedPage parseStrict( final String text ) throws FrontmatterParseException {
        if ( text == null || text.isEmpty() ) {
            return new ParsedPage( Map.of(), text == null ? "" : text );
        }

        final String yamlBlock;
        final String body;
        final SplitResult result = split( text );
        if ( result instanceof NoFrontmatter ) {
            return new ParsedPage( Map.of(), text );
        } else if ( result instanceof Unclosed ) {
            // Opened a block but never closed it. parse() falls back to "no frontmatter";
            // strict parsing flags this so the agent knows the closing --- is missing.
            throw new FrontmatterParseException(
                    "Frontmatter block opened with '---' but no closing '---' found before end of page.",
                    -1, -1 );
        } else if ( result instanceof EmptyBlock eb ) {
            // Empty frontmatter block — valid, no parsing to do.
            return new ParsedPage( Map.of(), eb.body() );
        } else {
            final Block block = ( Block ) result;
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
     * stays a thin policy wrapper around {@link #split(String)} + this load.
     */
    private static ParsedPage loadStrict( final String yamlBlock, final String body ) throws FrontmatterParseException {
        try {
            final Yaml yaml = HARDENED_YAML.get();
            final Object parsed = yaml.load( yamlBlock );
            if ( isCyclic( parsed ) ) {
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
