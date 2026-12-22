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
package com.wikantik.pagegraph.references;

import com.wikantik.api.core.Attachment;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.api.frontmatter.ParsedPage;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.api.parser.MarkdownLinkScanner;
import com.wikantik.api.parser.WikiLinkSyntax;
import com.wikantik.markdown.extensions.fences.RenderedFenceRegistry;
import com.wikantik.markdown.extensions.fences.RenderedFenceScanner;
import com.wikantik.parser.markdown.ReaderComments;
import com.wikantik.wikilink.WikiLinkResolver;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Extracts the page names a page's text links to: Markdown links, native {@code [[ ]]} links and embeds, rendered-fence
 * click targets, and the frontmatter {@code related} list. Lightweight scanning, not the full render.
 * <p>
 * Split out of {@link DefaultReferenceManager}. It is stateless apart from the lazily built native-link resolver and
 * takes no locks. Logs under the manager's logger name.
 */
final class WikiLinkScanner {

    private static final Logger LOG = LogManager.getLogger( DefaultReferenceManager.class );

    private final Engine engine;
    private final AttachmentManager attachmentManager;
    private volatile WikiLinkResolver wikiLinkResolver;

    WikiLinkScanner( final Engine engine, final AttachmentManager attachmentManager ) {
        this.engine = engine;
        this.attachmentManager = attachmentManager;
    }

    /** Test seam: replaces the resolver used to canonicalise native link targets. */
    void setWikiLinkResolver( final WikiLinkResolver resolver ) {
        this.wikiLinkResolver = resolver;
    }

    private WikiLinkResolver resolver() {
        WikiLinkResolver r = wikiLinkResolver;
        if ( r == null ) {
            r = WikiLinkResolver.forEngine( engine );
            wikiLinkResolver = r;
        }
        return r;
    }

    /**
     * Extracts all internal wiki links from a page's raw text using lightweight
     * regex scanning instead of the full Markdown rendering pipeline.
     *
     * <p>This is a critical performance optimization: the old implementation
     * invoked {@code textToHTML()} (full Flexmark parse + AST + post-processors)
     * just to collect links.  The regex approach is 10-50x faster and produces
     * the same result for explicit Markdown links.  It also picks up semantic
     * links from the frontmatter {@code related} field.
     *
     * @param page     the WikiPage to scan (used to find its own attachments)
     * @param pagedata the raw page contents (may include YAML frontmatter)
     * @return a Collection of local wiki page names referenced in the text
     */
    Collection< String > scan( final Page page, final String pagedata ) {
        final ParsedPage parsed = FrontmatterParser.parse( pagedata );
        // A link inside a %%comment%% is not on the page the reader sees: no edge, no backlink.
        final String body = ReaderComments.strip( parsed.body() );

        // Extract explicit Markdown links from body via regex (microseconds, not milliseconds)
        final Set< String > links = new LinkedHashSet<>();
        final Set< String > markdownTargets = MarkdownLinkScanner.findMarkdownLinks( body );
        final List< WikiLinkSyntax.WikiLinkRef > nativeLinks = WikiLinkSyntax.findAll( body );
        final Set< String > ownAttachments = markdownTargets.isEmpty() && nativeLinks.isEmpty()
            ? Set.of() : attachmentNamesOf( page );
        for ( final String target : markdownTargets ) {
            // The renderer serves [text](file) and ![alt](file) from the page's own attachment of that name
            final String own = page.getName() + "/" + target;
            links.add( ownAttachments.contains( own ) ? own : target );
        }
        addNativeWikiLinks( links, page, nativeLinks, ownAttachments );
        // Click targets of rendered fences (Mermaid diagrams); the scanner returns at once when no fence marker exists
        links.addAll( RenderedFenceScanner.pageLinks( body, RenderedFenceRegistry.defaults() ) );

        // Also extract "related" links from frontmatter metadata
        final Object related = parsed.metadata().get( "related" );
        if ( related instanceof List< ? > relatedList ) {
            for ( final Object r : relatedList ) {
                final String name = r.toString();
                if ( !name.isBlank() ) {
                    links.add( name );
                }
            }
        }

        return links;
    }

    /** Adds the resolved targets of the page's {@code [[ ]]} links and {@code ![[ ]]} embeds. */
    private void addNativeWikiLinks( final Set< String > links, final Page page,
                                     final List< WikiLinkSyntax.WikiLinkRef > nativeLinks, final Set< String > ownAttachments ) {
        for ( final WikiLinkSyntax.WikiLinkRef ref : nativeLinks ) {
            if ( ref.isSamePage() ) {
                continue;
            }
            if ( ref.isAttachment() ) {
                links.add( resolver().resolve( ref.pageName() ).pageName() + "/" + ref.fileName() );
                continue;
            }
            final String own = page.getName() + "/" + ref.target();
            if ( ownAttachments.contains( own ) ) {
                links.add( own );
            } else {
                links.add( resolver().resolve( ref.target() ).pageName() );
            }
        }
    }

    /** Full names ({@code Owner/file}) of the attachments of {@code page}; empty when they cannot be listed. */
    private Set< String > attachmentNamesOf( final Page page ) {
        try {
            final Set< String > names = new HashSet<>();
            for ( final Attachment att : attachmentManager.listAttachments( page ) ) {
                names.add( att.getName() );
            }
            return names;
        } catch ( final ProviderException | RuntimeException e ) {
            LOG.warn( "Could not list attachments of '{}' while scanning wikilinks: {}", page.getName(), e.getMessage(), e );
            return Set.of();
        }
    }
}
