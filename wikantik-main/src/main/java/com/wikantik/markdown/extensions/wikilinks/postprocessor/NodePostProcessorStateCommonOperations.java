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
package com.wikantik.markdown.extensions.wikilinks.postprocessor;

import com.vladsch.flexmark.util.ast.Node;
import com.vladsch.flexmark.util.ast.NodeTracker;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.ContextEnum;
import com.wikantik.markdown.nodes.WikantikLink;
import com.wikantik.parser.MarkupParser;


/**
 * Internal class with common post-processor operations.
 */
class NodePostProcessorStateCommonOperations {

    /**
     * Replaces {@code node} with {@code content}, which adopts {@code node}'s children. The content is inserted after the
     * node's previous sibling or, when it has none, after its next sibling (so it follows that sibling); a node with no
     * sibling at all is replaced in place.
     */
    static void addContent( final NodeTracker state, final Node node, final Node content ) {
        final Node previous = node.getPrevious() != null ? node.getPrevious() : node.getNext();
        ( previous != null ? previous : node ).insertAfter( content );
        node.unlink();
        state.nodeRemoved( node );
        content.takeChildren( node );
        state.nodeAddedWithChildren( content );
    }

    static void addOutlinkImage( final NodeTracker state, final Node node, final Context wikiContext, final boolean useOutlinkImage ) {
        final Boolean wysiwygVariable = wikiContext.getVariable( Context.VAR_WYSIWYG_EDITOR_MODE );
        final boolean wysiwygEditorMode = wysiwygVariable != null && wysiwygVariable;

        if( useOutlinkImage && !wysiwygEditorMode ) {
            final String outlinkImageUrl = wikiContext.getURL( ContextEnum.PAGE_NONE.getRequestContext(), MarkupParser.OUTLINK_IMAGE );
            final WikiHtmlInline img = WikiHtmlInline.of( "<img class=\""+ MarkupParser.OUTLINK + "\" " + "alt=\"\" src=\""+ outlinkImageUrl + "\" />" ) ;
            node.insertAfter( img );
            state.nodeAdded( img );
        }
    }

    static String inlineLinkTextOnWysiwyg( final NodeTracker state, final WikantikLink link, final boolean wysiwygEditorMode ) {
        final String line = link.getUrl().toString();
        if( wysiwygEditorMode ) {
            final WikiHtmlInline content = WikiHtmlInline.of( "[" + line + "]()" );
            addContent( state, link, content );
        }
        return line;
    }

    static void makeError( final NodeTracker state, final Node node, final String errMsg ) {
        final WikiHtmlInline error = WikiHtmlInline.of( "<span class=\"error\">" + errMsg + "</span>" );
        addContent( state, node, error );
    }

}
