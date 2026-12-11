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
package com.wikantik.markdown.extensions.fences;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.vladsch.flexmark.ast.FencedCodeBlock;
import com.vladsch.flexmark.parser.Parser;
import com.vladsch.flexmark.util.ast.Node;
import com.wikantik.parser.markdown.MarkdownDocument;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@link RenderedFenceScanner} must find exactly the fences Flexmark renders, or a diagram's {@code click}
 * targets would be missing from (or invented in) the page's references. These documents differ only in how an
 * HTML block, an item or a paragraph around the fence is (or is not) closed.
 */
class RenderedFenceScannerHtmlBlockTest {

    private static List< String > flexmarkFences( final String md ) {
        final List< String > out = new ArrayList<>();
        collect( Parser.builder( MarkdownDocument.structuralOptions() ).build().parse( md ), out );
        return out;
    }

    private static void collect( final Node n, final List< String > out ) {
        for ( Node c = n.getFirstChild(); c != null; c = c.getNext() ) {
            if ( c instanceof FencedCodeBlock f ) {
                out.add( FenceInfo.parse( f.getInfo().toString() ).language() + "|" + f.getContentChars() );
            } else {
                collect( c, out );
            }
        }
    }

    private static List< String > scanned( final String md ) {
        return RenderedFenceScanner.scan( md ).stream().map( f -> f.info().language() + "|" + f.source() ).toList();
    }

    @ParameterizedTest
    @ValueSource( strings = {
        "- <div>\n```mermaid\nA-->B\n```\n",                    // the list item ends, and its HTML block with it
        "> <div>\n```mermaid\nA-->B\n```\n",                    // so does the blockquote
        "<div>\n-\n```mermaid\nA-->B\n```\n",                   // "-" is HTML text, not an empty item that ends it
        "<div>\n> x\n\n```mermaid\nA-->B\n```\n",               // as is a "> " line
        "\t\n<x>\n```mermaid\nA-->B\n```\n",                    // a tab-only line is blank, so <x> opens an HTML block
        "-\n<x>\n```mermaid\nA-->B\n```\n",                     // an empty item is not a paragraph either
        "<!doctype html>\n<x>\n```mermaid\nA-->B\n```\n",       // <!doctype is text: only <!DOCTYPE (upper case) opens one
        "<textarea\n```mermaid\nA-->B\n```\n",                  // textarea is not a raw-text tag here
        "<script>\n</textarea>\n```mermaid\nA-->B\n```\n",      // and </textarea> does not end a script block
        "text\n2. ```mermaid\nA-->B\n```\n",                    // an item not numbered 1 cannot interrupt a paragraph
        "text\n2.\n<x>\n```mermaid\nA-->B\n```\n",              // nor can an empty one
        "text\n     indented\n<x>\n```mermaid\nA-->B\n```\n",  // an over-indented line continues the paragraph
        "---\n<x>\n```mermaid\nA-->B\n```\n",                   // a thematic break is not a paragraph
        "text\n---\n<x>\n```mermaid\nA-->B\n```\n",             // nor is a setext underline
        "<search>\n```mermaid\nA-->B\n```\n",                   // search is not a block tag, but source and meta are
        "<source>\n```mermaid\nA-->B\n```\n",
        "```mermaid\nA-->B\n~~~ x~\n```\n",
        "1. a\nlazy\n2. ```mermaid\nA\n```\n",                 // a lazy line closes the item: 2. is a sibling, not an interruption
        "- <div>\n> ```mermaid\nA\n```\n",                    // the item ends, and the "> " line opens a blockquote
        "- <div>\n> > ```mermaid\nA\n```\n",
        "> - <div>\n> > ```mermaid\n> > A\n> > ```\n",
        "- \n- <span>\n> ```mermaid\nA-->B\n```\n",
        "* \n   > <div>\n> > \n> ```mermaid\nA\n```\n",
        "- - -\n  <div>\n```mermaid\nA\n```\n",                // "- - -" is a thematic break, not nested empty items
        "* * *\n<x>\n```mermaid\nA\n```\n",
        "---\n<x>\n```mermaid\nA\n```\n",
        "- - -\n<x>\n```mermaid\nA\n```\n",
        "-- \n<x>\n```mermaid\nA\n```\n",
        "--x\n<x>\n```mermaid\nA\n```\n",
        "***\n<x>\n```mermaid\nA\n```\n",
        "_ _ _\n<x>\n```mermaid\nA\n```\n",
        "-*-\n<x>\n```mermaid\nA\n```\n",
        "- * _\n<x>\n```mermaid\nA\n```\n",
        "*\t*\t* \t\n<x>\n```mermaid\nA\n```\n",
    } )
    void scannerAgreesWithFlexmark( final String md ) {
        assertEquals( flexmarkFences( md ), scanned( md ), md );
    }

    @ParameterizedTest
    @ValueSource( strings = { "-", "- ", "*", "_", "-x" } )
    void aVeryLongRunLineNeitherOverflowsTheStackNorHidesTheFence( final String unit ) {
        final String line = "-x".equals( unit ) ? "-".repeat( 5000 ) + "x" : unit.repeat( 100_000 / unit.length() );
        final String md = line + "\n<x>\n```mermaid\nA\n```\n";
        // not compared with Flexmark (its own regexes overflow on such lines): a break line leaves "<x>" an HTML block
        // that swallows the fence, a paragraph line ("-x") does not
        assertEquals( "-x".equals( unit ) ? 1 : 0, scanned( md ).size() );
    }

    @Test
    void htmlBlockInItemDoesNotSwallowFenceAfterTheItem() {
        assertEquals( 1, scanned( "- <div>\n```mermaid\nA-->B\n```\n" ).size() );
    }
}
