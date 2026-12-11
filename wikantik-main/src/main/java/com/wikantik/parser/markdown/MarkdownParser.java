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
package com.wikantik.parser.markdown;

import com.vladsch.flexmark.ast.Link;
import com.vladsch.flexmark.parser.Parser;
import com.vladsch.flexmark.util.ast.Node;
import com.vladsch.flexmark.util.ast.NodeVisitor;
import com.vladsch.flexmark.util.ast.VisitHandler;
import com.vladsch.flexmark.util.sequence.BasedSequence;
import com.wikantik.markdown.extensions.fences.RenderedFenceRegistry;
import com.wikantik.markdown.extensions.fences.RenderedFenceScanner;
import com.wikantik.api.core.Context;
import com.wikantik.auth.acl.AclDirectiveText;
import com.wikantik.auth.subsystem.AuthSubsystemBridge;
import com.wikantik.page.subsystem.PageSubsystemBridge;
import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.api.frontmatter.ParsedPage;
import com.wikantik.parser.MarkupParser;
import com.wikantik.parser.RenderDepth;
import com.wikantik.parser.WikiDocument;

import java.io.IOException;
import java.io.Reader;
import java.util.Map;


/**
 * Class handling the markdown parsing.
 */
public class MarkdownParser extends MarkupParser {

    private final Parser parser;

    /** Built on first need: the parse without the attributes extension, the render's fallback. */
    private Parser noAttributesParser;

    /** Bare parser for the preformatted last resort. */
    private static final Parser PLAIN = FlexmarkParsers.builder().build();

    private static final org.apache.logging.log4j.Logger LOG = org.apache.logging.log4j.LogManager.getLogger( MarkdownParser.class );

    /** Bare Flexmark parser (no JSPWiki extensions) used solely for link collection. */
    private static final Parser LINK_SCANNER = FlexmarkParsers.builder().build();

    public MarkdownParser( final Context context, final Reader in ) {
        super( context, in );
        if( AuthSubsystemBridge.fromLegacyEngine( context.getEngine() ).users().getUserDatabase() == null ||
            AuthSubsystemBridge.fromLegacyEngine( context.getEngine() ).authorization() == null ) {
            disableAccessRules();
        }
        context.getPage().setHasMetadata();
        parser = FlexmarkParsers.builder( MarkdownDocument.options( context, isImageInlining(), getInlineImagePatterns() ) ).build();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public WikiDocument parse() throws IOException {
        final String rawText = readFully( in );
        final ParsedPage parsed = FrontmatterParser.parse( rawText );

        for ( final Map.Entry< String, Object > entry : parsed.metadata().entrySet() ) {
            context.getPage().setAttribute( entry.getKey(), entry.getValue() );
        }

        // [{...}] wiki-syntax references get () appended so Flexmark parses them as inline links, and $$...$$ display
        // math blocks become ```math fences for the GitLab extension (one place: RenderPathAccessRules reads the same)
        // Obsidian %%comments%% are not reader text: removed first (newlines kept), so nothing in one is parsed, linked or
        // budgeted. The access-rule reader does not go through here; it reads the stored text.
        final String readerBody = ReaderComments.strip( parsed.body() );
        final String body = MarkdownBodySource.prepare( readerBody ).text();

        // Collect links from a clean AST (before JSPWiki post-processors modify URLs)
        collectLinks( body );

        // The post-processor runs inside parseReader; hand it THIS parser's access-rule flag (it is toggled after
        // construction by RenderingManager.textToHTML) instead of letting it consult a fresh parser's default.
        context.setVariable( com.wikantik.markdown.extensions.wikilinks.postprocessor.AccessRuleLinkNodePostProcessorState
                .VAR_PARSE_ACCESS_RULES, isParseAccessRules() );

        // Plugins run inside parseReader: a textToHTML they make is nested and must leave server fences unresolved.
        final Node document;
        RenderDepth.enter();
        try {
            document = parseBounded( body, readerBody );
        } finally {
            RenderDepth.leave();
        }
        final MarkdownDocument md = new MarkdownDocument( context.getPage(), document );
        md.setContext( context );

        return md;
    }

    /**
     * Parses {@code body} through a read budget ({@link BudgetedText}). A crafted body can make the attributes
     * extension's expression quadratic or overflow the stack, so on exhaustion (or any parse failure) it is parsed again
     * without that extension (cosmetic only), and if that fails too {@code readerBody} is shown as escaped preformatted
     * text, without its access rules.
     *
     * <p>A parse that returns has its budget disarmed: the document's nodes read their characters through the
     * {@link BudgetedText}, and a cached document is rendered again on every view that misses the HTML cache.
     *
     * <p>A fallback forced by the budget is a pure function of the text, so the render caches keep it. One forced by a
     * {@link StackOverflowError} is not: how much stack is left depends on how deeply the render is nested (an embed, an
     * {@code InsertPage}), so that render is marked {@link Context#VAR_VIEWER_SENSITIVE} and never cached.
     */
    private Node parseBounded( final String body, final String readerBody ) {
        if ( NestingGuard.tooDeep( body ) ) {
            return tooDeepFallback( body, readerBody );
        }
        try {
            final Node parsed = budgetedParse( parser, body );
            if ( tooDeep( parsed ) ) {
                return tooDeepFallback( body, readerBody );
            }
            return parsed;
        } catch ( final RuntimeException | StackOverflowError e ) {
            neverCacheAfter( e );
            LOG.warn( "render budget: page {} ({} chars) fell back to a parse without attributes after {}",
                    context.getPage().getName(), body.length(), e.toString() );
        }
        try {
            final Node parsed = budgetedParse( noAttributesParser(), body );
            if ( tooDeep( parsed ) ) {
                return tooDeepFallback( body, readerBody );
            }
            return parsed;
        } catch ( final RuntimeException | StackOverflowError e ) {
            neverCacheAfter( e );
            LOG.warn( "render budget: page {} ({} chars) fell back to preformatted text after {}",
                    context.getPage().getName(), body.length(), e.toString() );
        }
        return preformatted( readerBody, Boolean.TRUE.equals( context.getVariable( Context.VAR_WYSIWYG_EDITOR_MODE ) ) );
    }

    /**
     * Deepest block nesting (block quotes, list items) the render accepts. Flexmark's renderers and visitors recurse once
     * per level, so a crafted {@code "1. " x 6000} body would overflow a request thread's stack at render time. Real pages
     * nest a handful of levels. A document deeper than this is shown as preformatted text, a pure function of the text.
     */
    static final int MAX_NESTING_DEPTH = 100;

    /** Whether the AST is nested deeper than {@link #MAX_NESTING_DEPTH}; walked without recursion. */
    static boolean tooDeep( final Node root ) {
        Node node = root;
        int depth = 0;
        while ( node != null ) {
            if ( node.getFirstChild() != null ) {
                node = node.getFirstChild();
                if ( ++depth > MAX_NESTING_DEPTH ) {
                    return true;
                }
            } else {
                while ( node != null && node != root && node.getNext() == null ) {
                    node = node.getParent();
                    depth--;
                }
                node = node == null || node == root ? null : node.getNext();
            }
        }
        return false;
    }

    private Node tooDeepFallback( final String body, final String readerBody ) {
        LOG.warn( "render nesting: page {} ({} chars) nests blocks deeper than {} levels; shown as preformatted text",
                context.getPage().getName(), body.length(), MAX_NESTING_DEPTH );
        return preformatted( readerBody, Boolean.TRUE.equals( context.getVariable( Context.VAR_WYSIWYG_EDITOR_MODE ) ) );
    }

    private static Node budgetedParse( final Parser parser, final String body ) {
        final BudgetedText text = BudgetedText.of( body, BudgetedText.budgetFor( body.length() ) );
        final Node document = parser.parse( BasedSequence.of( text ) );
        text.disarm();
        return document;
    }

    private void neverCacheAfter( final Throwable failure ) {
        if ( failure instanceof StackOverflowError ) {
            context.setVariable( Context.VAR_VIEWER_SENSITIVE, Boolean.TRUE );
        }
    }

    private Parser noAttributesParser() {
        if ( noAttributesParser == null ) {
            noAttributesParser = FlexmarkParsers.builder( MarkdownDocument.options( context, isImageInlining(), getInlineImagePatterns(), false ) ).build();
        }
        return noAttributesParser;
    }

    /**
     * The body as one indented code block: nothing in it is interpreted, and the renderer escapes it. Like every display
     * render, it shows no access rule ({@link AclDirectiveText}), unless the render is the WYSIWYG editor's, which renders
     * the markup back for editing.
     *
     * @param body      the reader body (comments removed)
     * @param keepRules whether to keep the access rules (the WYSIWYG editor's render only)
     */
    static Node preformatted( final String body, final boolean keepRules ) {
        final String shown = keepRules ? body : AclDirectiveText.strip( body );
        return PLAIN.parse( "    " + shown.replace( "\r\n", "\n" ).replace( "\n", "\n    " ) );
    }

    /**
     * Parses the body with a bare Flexmark parser (no JSPWiki extensions) and walks
     * the AST to find Link nodes, reporting them to the inherited mutator chains
     * so that ReferenceManager automatically tracks links in Markdown pages.
     */
    private void collectLinks( final String body ) {
        if( localLinkMutatorChain.isEmpty() && externalLinkMutatorChain.isEmpty() && attachmentLinkMutatorChain.isEmpty() ) {
            return; // no hook to feed: skip the second full parse (renders and metadata parses register none)
        }
        if ( NestingGuard.tooDeep( body ) ) {
            LOG.warn( "link collection: page {} nests blocks too deeply; its links are not collected", context.getPage().getName() );
            return;
        }
        final Node root = LINK_SCANNER.parse( body );

        new NodeVisitor( new VisitHandler<>( Link.class, this::reportLink ) ).visit( root );

        // Diagram click targets inside rendered fences are page references too (the bare parser sees only code)
        for ( final String page : RenderedFenceScanner.pageLinks( body, RenderedFenceRegistry.defaults() ) ) {
            callMutatorChain( localLinkMutatorChain, page );
        }
    }

    /**
     * Routes one scanned link to the matching mutator chain. An empty URL is a wiki-style {@code [PageName]()} whose
     * text is the page name (plugin calls, which start with {@code {}, are not pages). Otherwise external URLs, then
     * attachments, then local page names are tried in that order; anchors ({@code #...}) are skipped as they are not
     * page references.
     */
    private void reportLink( final Link link ) {
        final String url = link.getUrl().toString();
        if( url.isEmpty() ) {
            final String text = link.getText().toString();
            if( !text.isEmpty() && !text.startsWith( "{" ) ) {
                reportLocalPage( text );
            }
            return;
        }

        if( linkParsingOperations.isExternalLink( url ) ) {
            callMutatorChain( externalLinkMutatorChain, url );
        } else if( !url.startsWith( "#" ) ) { // skip anchors/footnotes — not page references
            final String attachment = PageSubsystemBridge.fromLegacyEngine( context.getEngine() )
                    .attachments()
                    .getAttachmentInfoName( context, url );
            if( attachment != null ) {
                callMutatorChain( attachmentLinkMutatorChain, attachment );
            } else {
                reportLocalPage( url );
            }
        }
    }

    /** Reports a local wiki page, dropping an optional {@code #section} suffix; a bare anchor yields nothing. */
    private void reportLocalPage( final String target ) {
        final int hash = target.indexOf( '#' );
        final String pageName = hash >= 0 ? target.substring( 0, hash ) : target;
        if( !pageName.isEmpty() ) {
            callMutatorChain( localLinkMutatorChain, pageName );
        }
    }

    private static String readFully( final Reader reader ) throws IOException {
        final StringBuilder sb = new StringBuilder();
        final char[] buf = new char[ 4096 ];
        int n;
        while ( ( n = reader.read( buf ) ) != -1 ) {
            sb.append( buf, 0, n );
        }
        return sb.toString();
    }

}
