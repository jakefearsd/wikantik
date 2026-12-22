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

import com.vladsch.flexmark.ext.attributes.AttributesExtension;
import com.vladsch.flexmark.ext.autolink.AutolinkExtension;
import com.vladsch.flexmark.ext.definition.DefinitionExtension;
import com.vladsch.flexmark.ext.footnotes.FootnoteExtension;
import com.vladsch.flexmark.ext.gfm.strikethrough.StrikethroughExtension;
import com.vladsch.flexmark.ext.gfm.tasklist.TaskListExtension;
import com.vladsch.flexmark.ext.gitlab.GitLabExtension;
import com.vladsch.flexmark.ext.tables.TablesExtension;
import com.vladsch.flexmark.ext.toc.TocExtension;
import com.vladsch.flexmark.ext.wikilink.WikiLinkExtension;
import com.vladsch.flexmark.html.HtmlRenderer;
import com.vladsch.flexmark.parser.Parser;
import com.vladsch.flexmark.parser.ParserEmulationProfile;
import com.vladsch.flexmark.util.ast.Node;
import com.vladsch.flexmark.util.data.MutableDataSet;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.Page;
import com.wikantik.markdown.MarkdownForWikantikExtension;
import com.wikantik.markdown.extensions.callouts.BlockStructureBarrier;
import com.wikantik.markdown.extensions.callouts.CalloutExtension;
import com.wikantik.markdown.extensions.fences.RenderedFenceExtension;
import com.wikantik.markdown.extensions.fences.RenderedFenceRegistry;
import com.wikantik.markdown.extensions.highlight.HighlightExtension;
import com.wikantik.markdown.extensions.inlinetags.InlineTagExtension;
import com.wikantik.parser.MarkupParser;
import com.wikantik.parser.WikiDocument;

import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;


/**
 * A page's parsed Markdown tree, and the parser and renderer option sets every Markdown parse in the wiki starts from.
 */
public class MarkdownDocument extends WikiDocument {

    private static final long serialVersionUID = 1L;

    // Stock flexmark extensions are stateless configuration carriers — flexmark's
    // own guidance is to create them once and share across parsers/renderers.
    // Only MarkdownForWikantikExtension is context-bound and must stay per-call.
    private static final com.vladsch.flexmark.util.misc.Extension ATTRIBUTES_EXT = AttributesExtension.create();
    // GFM autolinks: a bare URL, www. address or email links, as on GitHub, in Obsidian and in the editor
    private static final com.vladsch.flexmark.util.misc.Extension AUTOLINK_EXT = AutolinkExtension.create();
    private static final com.vladsch.flexmark.util.misc.Extension BLOCK_STRUCTURE_EXT = BlockStructureBarrier.create();
    private static final com.vladsch.flexmark.util.misc.Extension CALLOUT_EXT = CalloutExtension.create();
    private static final com.vladsch.flexmark.util.misc.Extension DEFINITION_EXT = DefinitionExtension.create();
    private static final com.vladsch.flexmark.util.misc.Extension FOOTNOTE_EXT = FootnoteExtension.create();
    private static final com.vladsch.flexmark.util.misc.Extension GITLAB_EXT = GitLabExtension.create();
    private static final com.vladsch.flexmark.util.misc.Extension RENDERED_FENCE_EXT =
            RenderedFenceExtension.create( RenderedFenceRegistry.defaults() );
    private static final com.vladsch.flexmark.util.misc.Extension HIGHLIGHT_EXT = HighlightExtension.create();
    private static final com.vladsch.flexmark.util.misc.Extension INLINE_TAG_EXT = InlineTagExtension.create();
    // GFM strikethrough: double tilde only (StrikethroughExtension), so a single "~x~" stays literal prose.
    private static final com.vladsch.flexmark.util.misc.Extension STRIKETHROUGH_EXT = StrikethroughExtension.create();
    private static final com.vladsch.flexmark.util.misc.Extension TASKLIST_EXT = TaskListExtension.create();
    private static final com.vladsch.flexmark.util.misc.Extension TABLES_EXT = TablesExtension.create();
    private static final com.vladsch.flexmark.util.misc.Extension TOC_EXT = TocExtension.create();
    private static final com.vladsch.flexmark.util.misc.Extension WIKILINK_EXT = WikiLinkExtension.create();

    private final transient Node md;

    public MarkdownDocument( final Page page, final Node md ) {
        super( page );
        this.md = md;
    }

    public Node getMarkdownNode() {
        return md;
    }

    /**
     * Configuration options for MarkdownRenderers.
     *
     * @param context current wiki context
     * @return configuration options for MarkdownRenderers.
     */
    public static MutableDataSet options( final Context context, final boolean isImageInlining, final List< Pattern > inlineImagePatterns ) {
        return options( context, isImageInlining, inlineImagePatterns, true );
    }

    /**
     * As {@link #options(Context, boolean, List)}, optionally without the attributes extension ({@code {.class #id}}).
     * The render's fallback after a parse over budget: attributes are cosmetic, and their backtracking expression is
     * what a crafted page makes expensive (see {@link BudgetedText}).
     *
     * @param withAttributes whether to include the attributes extension
     */
    public static MutableDataSet options( final Context context, final boolean isImageInlining, final List< Pattern > inlineImagePatterns,
                                          final boolean withAttributes ) {
        final MutableDataSet options = structuralOptions();
        options.set( HtmlRenderer.ESCAPE_HTML, !context.getBooleanWikiProperty( MarkupParser.PROP_ALLOWHTML, false ) );
        final List< com.vladsch.flexmark.util.misc.Extension > extensions = new java.util.ArrayList<>(
                Arrays.asList( new MarkdownForWikantikExtension( context, isImageInlining, inlineImagePatterns ),
                               ATTRIBUTES_EXT, AUTOLINK_EXT, DEFINITION_EXT, FOOTNOTE_EXT,
                               GITLAB_EXT, RENDERED_FENCE_EXT, TABLES_EXT, TOC_EXT, CALLOUT_EXT, WIKILINK_EXT,
                               STRIKETHROUGH_EXT, HIGHLIGHT_EXT, INLINE_TAG_EXT, TASKLIST_EXT ) );
        if ( !withAttributes ) {
            extensions.remove( ATTRIBUTES_EXT );
        }
        options.set( Parser.EXTENSIONS, extensions );
        return options;
    }

    /**
     * The context-free parser/renderer options and stateless extensions every Wikantik Markdown parse uses.
     * {@link #options} layers the context-bound extension and the HTML-escape policy on top; the mention scan
     * parses with this alone so its AST has the same node kinds as the rendered page.
     *
     * @return a fresh option set
     */
    public static MutableDataSet structuralOptions() {
        final MutableDataSet options = new MutableDataSet();
        options.setFrom( ParserEmulationProfile.COMMONMARK );
        options.set( AttributesExtension.ASSIGN_TEXT_ATTRIBUTES, true );
        // align style of Markdown's footnotes extension with wikantik footnotes refs
        options.set( FootnoteExtension.FOOTNOTE_LINK_REF_CLASS, MarkupParser.CLASS_FOOTNOTE_REF );
        // GFM tables: a delimiter cell needs only one dash (`|-|`, `| :-: |`), as GFM, Obsidian and the editor accept
        options.set( TablesExtension.MIN_SEPARATOR_DASHES, 1 );
        // ... and a table needs a header row: a lone delimiter row (`|-|`) is text, as GFM, remark-gfm and the editor read it
        options.set( TablesExtension.MIN_HEADER_ROWS, 1 );
        // GitLab extension: enable only block math rendering (```math fenced blocks).
        // Disable the GitLab inline math parser ($`...`$ syntax) — we register our own
        // InlineMathParser for the standard $...$ convention instead.
        options.set( GitLabExtension.INLINE_MATH_PARSER, false );
        options.set( GitLabExtension.RENDER_BLOCK_MATH, true );
        options.set( GitLabExtension.INLINE_MATH_CLASS, "math-inline" );
        options.set( GitLabExtension.BLOCK_MATH_CLASS, "math-display" );
        options.set( GitLabExtension.DEL_PARSER, false );
        options.set( GitLabExtension.INS_PARSER, false );
        options.set( GitLabExtension.BLOCK_QUOTE_PARSER, false );
        options.set( GitLabExtension.RENDER_VIDEO_IMAGES, false );
        options.set( GitLabExtension.RENDER_VIDEO_LINK, false );
        options.set( GitLabExtension.RENDER_BLOCK_MERMAID, false );
        // Native [[Page]] syntax: the extension only locates tokens; WikiLinkSyntax re-parses each one
        options.set( WikiLinkExtension.LINK_FIRST_SYNTAX, true );
        options.set( WikiLinkExtension.ALLOW_ANCHORS, true );
        options.set( WikiLinkExtension.ALLOW_PIPE_ESCAPE, true );
        options.set( WikiLinkExtension.IMAGE_LINKS, true );
        // GFM task lists: read-only checkbox, GitHub class names
        options.set( TaskListExtension.ITEM_DONE_MARKER,
                     "<input type=\"checkbox\" class=\"task-list-item-checkbox\" checked=\"\" disabled=\"\" /> " );
        options.set( TaskListExtension.ITEM_NOT_DONE_MARKER,
                     "<input type=\"checkbox\" class=\"task-list-item-checkbox\" disabled=\"\" /> " );
        options.set( TaskListExtension.TIGHT_ITEM_CLASS, "task-list-item" );
        options.set( TaskListExtension.LOOSE_ITEM_CLASS, "task-list-item" );
        // BLOCK_STRUCTURE_EXT first: it stands where the rendered page's block-id post-processor stands (see its doc)
        options.set( Parser.EXTENSIONS, Arrays.asList( BLOCK_STRUCTURE_EXT, ATTRIBUTES_EXT, AUTOLINK_EXT, DEFINITION_EXT, FOOTNOTE_EXT,
                                                       GITLAB_EXT, RENDERED_FENCE_EXT, TABLES_EXT, TOC_EXT, CALLOUT_EXT, WIKILINK_EXT,
                                                       STRIKETHROUGH_EXT, HIGHLIGHT_EXT, INLINE_TAG_EXT, TASKLIST_EXT ) );
        return options;
    }

}
