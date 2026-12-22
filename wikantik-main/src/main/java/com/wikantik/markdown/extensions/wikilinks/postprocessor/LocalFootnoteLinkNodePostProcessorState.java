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
import com.vladsch.flexmark.util.sequence.CharSubSequence;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.ContextEnum;
import com.wikantik.markdown.nodes.WikantikLink;


/**
 * {@link NodePostProcessorState} which further post processes local footnote links.
 */
public class LocalFootnoteLinkNodePostProcessorState implements NodePostProcessorState< WikantikLink > {

    private final Context wikiContext;

    public LocalFootnoteLinkNodePostProcessorState( final Context wikiContext ) {
        this.wikiContext = wikiContext;
    }

    /**
     * {@inheritDoc}
     *
     * @see NodePostProcessorState#process(NodeTracker, Node) 
     */
    @Override
    public void process( final NodeTracker state, final WikantikLink link ) {
        // Fragment-only links like [text](#heading-id) are same-page anchors;
        // routing them through PAGE_VIEW URL construction percent-encodes the
        // '#' and produces a bogus /wiki/%23heading-id wiki-page link.
        final String url = link.getUrl().toString();
        if( url.startsWith( "#" ) ) {
            return;
        }
        link.setUrl( CharSubSequence.of( wikiContext.getURL( ContextEnum.PAGE_VIEW.getRequestContext(), url ) ) );
    }

}
