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
package com.wikantik.plugin;

import com.wikantik.api.core.Engine;
import com.wikantik.render.subsystem.RenderingSubsystemBridge;

import java.util.Collection;
import java.util.Iterator;

/**
 * Turns a collection of page names into link markup (Markdown or legacy wiki syntax) with the before / after /
 * separator decoration of the referral plugins. Stateless: all decoration is passed in by the plugin.
 */
final class ReferralLinkList {

    private ReferralLinkList() {
    }

    /**
     * Makes link text from a collection of page names.
     *
     * @param engine        the engine (supplies title beautification)
     * @param links         collection to make into link text
     * @param separator     separator string to use
     * @param numItems      how many items to show, or {@link AbstractReferralPlugin#ALL_ITEMS}
     * @param before        text written before each item
     * @param after         text written after each item
     * @param useWikiSyntax {@code true} for legacy {@code [title|page]} links, {@code false} for Markdown links
     * @return the markup, empty when there is nothing to list
     */
    static String wikitize( final Engine engine, final Collection< String > links, final String separator,
                            final int numItems, final String before, final String after, final boolean useWikiSyntax ) {
        if( links == null || links.isEmpty() ) {
            return "";
        }

        final StringBuilder output = new StringBuilder();
        final boolean useMarkdownLinks = !useWikiSyntax;

        // In Markdown mode the default JSPWiki line-break separator ("\\") renders as a literal
        // backslash.  When the caller has not overridden before/after, switch to Markdown bullet
        // list syntax so items appear as a proper <ul> list.
        final String effectiveBefore;
        final String effectiveAfter;
        if( useMarkdownLinks && "".equals( before ) && "\\\\".equals( after ) ) {
            effectiveBefore = "* ";
            effectiveAfter  = "\n";
        } else {
            effectiveBefore = before;
            effectiveAfter  = after;
        }

        final Iterator< String > it = links.iterator();
        int count = 0;

        //  The output will be B Item[1] A S B Item[2] A S B Item[3] A
        while( it.hasNext() && ( (count < numItems) || ( numItems == AbstractReferralPlugin.ALL_ITEMS ) ) ) {
            final String value = it.next();
            if( count > 0 ) {
                output.append( effectiveAfter );
                output.append( separator );
            }

            output.append( effectiveBefore );

            final String title = RenderingSubsystemBridge.fromLegacyEngine( engine ).renderingManager().beautifyTitle( value );
            if( useMarkdownLinks ) {
                // Markdown link: [title](pageName)
                output.append('[').append( title ).append( "](" ).append( value ).append(')');
            } else {
                // Legacy wiki link: [title|pageName]
                output.append('[').append( title ).append('|').append( value ).append(']');
            }
            count++;
        }

        //  Output final item - if there have been none, no "after" is printed
        if( count > 0 ) {
            output.append( effectiveAfter );
        }

        return output.toString();
    }
}
