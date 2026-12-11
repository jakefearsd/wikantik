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
package com.wikantik.content;

import com.wikantik.api.parser.InlineLinkMatcher;
import com.wikantik.parser.MarkupParser;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Rewrites Markdown link targets (inline links and reference definitions) when a page is renamed. */
final class MarkdownLinkRenamer {

    private MarkdownLinkRenamer() { }

    /** A trailing Markdown link title: whitespace then a quoted string. */
    private static final Pattern LINK_TITLE = Pattern.compile( "\\s+(\"[^\"]*\"|'[^']*'|\\(.*)\\s*$" );

    /** A reference definition {@code [label]: destination "title"}: group 1 is the lead-in, 2 the destination. */
    private static final Pattern REF_DEFINITION =
            Pattern.compile( "^( {0,3}\\[(?!\\^)[^\\]\\r\\n]+\\]:[ \\t]*<?)([^\\s<>]+)(?=>?(?:[ \\t]+[\"'(].*)?[ \\t]*(?:\\r?\\n|\\z))", Pattern.MULTILINE );

    private static String rewriteInlineLinks( final String sourceText, final String from, final String to ) {
        final StringBuilder sb = new StringBuilder( sourceText.length() + 32 );

        final InlineLinkMatcher matcher = InlineLinkMatcher.outsideCode( sourceText );
        int start = 0;

        while( matcher.find( start ) ) {
            final String text = matcher.text();
            final String target = matcher.target();

            sb.append( sourceText, start, matcher.start() );
            if( target.isEmpty() ) {
                // [PageName]() convention: the text is the page name
                final String newText = replaceSingleLink( text, from, to );
                sb.append( '[' ).append( newText ).append( "]()" );
            } else {
                final Matcher title = LINK_TITLE.matcher( target );
                final String dest = title.find() ? target.substring( 0, title.start() ) : target;
                final String newDest = replaceSingleLink( dest, from, to );
                final String newTarget = newDest + target.substring( dest.length() );
                // A label that merely restates the old name ("Old", "Old#sec", "Old/file") follows the rename;
                // any other text, including words that contain the name, is the author's and stays.
                final String newText = newDest.equals( dest ) ? text : restatedLabel( text, from, to );
                sb.append( '[' ).append( newText ).append( "](" ).append( newTarget ).append( ')' );
            }

            start = matcher.end();
        }

        sb.append( sourceText.substring( start ) );

        return sb.toString();
    }

    /** {@code text} with its leading name replaced when the name is exactly {@code from} (suffix from '#' or '/' kept). */
    private static String restatedLabel( final String text, final String from, final String to ) {
        final int hash = text.indexOf( '#' );
        final int slash = text.indexOf( '/' );
        final int suffixStart = hash == -1 ? slash : slash == -1 ? hash : Math.min( hash, slash );
        final String name = suffixStart == -1 ? text : text.substring( 0, suffixStart );
        return name.equals( from ) ? to + text.substring( name.length() ) : text;
    }

    private static String rewriteReferenceDefinitions( final String text, final String from, final String to ) {
        final Matcher m = REF_DEFINITION.matcher( text );
        if( !m.find() ) {
            return text;
        }
        final boolean[] code = com.wikantik.api.parser.CodeMask.of( text );
        final StringBuilder sb = new StringBuilder( text.length() + 32 );
        int last = 0;
        do {
            if( code[ m.start() ] ) {
                continue;
            }
            final String dest = m.group( 2 );
            final String newDest = replaceSingleLink( dest, from, to );
            if( !newDest.equals( dest ) ) {
                sb.append( text, last, m.start( 2 ) ).append( newDest );
                last = m.end( 2 );
            }
        } while( m.find() );
        return sb.append( text, last, text.length() ).toString();
    }

    /**
     *  This method does a correct replacement of a single link, taking into account anchors and attachments.
     */
    private static String replaceSingleLink(final String original, final String from, final String newlink ) {
        final int hash = original.indexOf( '#' );
        final int slash = original.indexOf( '/' );
        // The page name ends at whichever of '#' or '/' comes first; everything from there on is kept once, verbatim.
        final int suffixStart = hash == -1 ? slash : slash == -1 ? hash : Math.min( hash, slash );
        String realLink = suffixStart == -1 ? original : original.substring( 0, suffixStart );

        realLink = MarkupParser.cleanLink( realLink );
        final String oldStyleRealLink = MarkupParser.wikifyLink( realLink );
        
        //WikiPage realPage  = context.getEngine().getPage( reallink );
        // WikiPage p2 = context.getEngine().getPage( from );

        //
        //  Yes, these point to the same page.
        //
        if( realLink.equals( from ) || original.equals( from ) || oldStyleRealLink.equals( from ) ) {
            return newlink + ( suffixStart > 0 ? original.substring( suffixStart ) : "" );
        }
        
        return original;
    }

    /**
     * Rewrites the targets of {@code [text](Page)}, {@code [text](Page "title")}, {@code [Page]()} and
     * {@code [label]: Page} reference definitions naming {@code from}. Only the target is rewritten: link text,
     * titles, fragments and all surrounding bytes are kept. Link syntax shown as code is left alone.
     */
    static String rewrite( final String sourceText, final String from, final String to ) {
        if( from.isEmpty() ) {
            return sourceText;
        }
        return rewriteReferenceDefinitions( rewriteInlineLinks( sourceText, from, to ), from, to );
    }
}
