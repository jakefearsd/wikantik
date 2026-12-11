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
package com.wikantik.markdown.extensions.wikilinks.attributeprovider;

import com.vladsch.flexmark.util.ast.Node;
import com.vladsch.flexmark.util.html.MutableAttributes;
import com.vladsch.flexmark.util.sequence.CharSubSequence;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.ContextEnum;
import com.wikantik.markdown.extensions.wikilinks.AbstractLinkState;
import com.wikantik.markdown.nodes.WikantikLink;
import com.wikantik.page.subsystem.PageSubsystemBridge;
import com.wikantik.parser.MarkupParser;

import java.util.List;
import java.util.regex.Pattern;


/**
 * {@link NodeAttributeProviderState} which sets the attributes for local links.
 */
public class LocalLinkAttributeProviderState extends AbstractLinkState implements NodeAttributeProviderState< WikantikLink > {

    private final boolean hasRef;

    public LocalLinkAttributeProviderState( final Context wikiContext,
                                            final boolean hasRef,
                                            final boolean isImageInlining,
                                            final List< Pattern > inlineImagePatterns ) {
        super( wikiContext, isImageInlining, inlineImagePatterns );
        this.hasRef = hasRef;
    }

    /**
     * {@inheritDoc}
     *
     * @see NodeAttributeProviderState#setAttributes(MutableAttributes, Node)
     */
    @Override
    public void setAttributes( final MutableAttributes attributes, final WikantikLink link ) {
        if( Boolean.TRUE.equals( wikiContext().getVariable( Context.VAR_LINKS_AS_TYPED ) ) ) {
            new LocalReadLinkAttributeProviderState( wikiContext() ).setAttributes( attributes, link );
            return;
        }
        final int hashMark = link.getUrl().toString().indexOf( '#' );
        final String attachment = PageSubsystemBridge.fromLegacyEngine( wikiContext().getEngine() ).attachments().getAttachmentInfoName( wikiContext(), link.getWikiLink() );
        if( attachment != null ) {
            if( !linkOperations().isImageLink( link.getUrl().toString(), isImageInlining(), inlineImagePatterns() ) ) {
                attributes.replaceValue( "class", MarkupParser.CLASS_ATTACHMENT );
                final String attlink = wikiContext().getURL( ContextEnum.PAGE_ATTACH.getRequestContext(), attachment );
                attributes.replaceValue( "href", attlink );
            } else {
                new ImageLinkAttributeProviderState( wikiContext(), attachment, hasRef ).setAttributes( attributes, link );
            }
        } else if( hashMark != -1 ) { // It's an internal Wiki link, but to a named section
            final String namedSection = link.getUrl().toString().substring( hashMark + 1 );
            // The page is what must exist: the URL (or typed link) still carries the #fragment
            final String typed = link.getWikiLink();
            final String pageOnly = link.getUrl().toString().substring( 0, hashMark );
            final String matchedLink = linkOperations().linkIfExists( namedSection.startsWith( "section-" ) && typed != null && typed.indexOf( '#' ) > 0
                    ? typed.substring( 0, typed.indexOf( '#' ) ) : pageOnly );
            if( matchedLink != null ) {
                if( !namedSection.startsWith( "section-" ) ) { // not yet rewritten by the post-processor
                    String sectref = "#section-" + wikiContext().getEngine().encodeName( matchedLink + "-" + MarkupParser.wikifyLink( namedSection ) );
                    sectref = sectref.replace('%', '_');
                    link.setUrl( CharSubSequence.of( link.getUrl().toString() + sectref ) );
                }
                new LocalReadLinkAttributeProviderState( wikiContext() ).setAttributes( attributes, link );
            } else {
                new LocalEditLinkAttributeProviderState( wikiContext(), link.getWikiLink() ).setAttributes( attributes, link );
            }
        } else {
            // the page is what exists, not its #fragment: [x](Page#anchor) is a read link when Page exists
            final String wikiLink = link.getWikiLink();
            final int fragment = wikiLink.indexOf( '#' );
            if( linkOperations().linkExists( fragment > 0 ? wikiLink.substring( 0, fragment ) : wikiLink ) ) {
                new LocalReadLinkAttributeProviderState( wikiContext() ).setAttributes( attributes, link );
            } else {
                new LocalEditLinkAttributeProviderState( wikiContext(), link.getWikiLink() ).setAttributes( attributes, link );
            }
        }
    }

}
