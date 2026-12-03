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

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YouTubeCallsTest {

    @Test
    void findsCallsWithAndWithoutParensIncludingInListItems() {
        final String body = "# T\n\n[{YouTube id='dQw4w9WgXcQ' title='First' uploaded='2026-11-30'}]()\n\n"
                + "- item [{YouTube id='abcdefghijk' title='Second, with {braces}' start='42'}]\n";
        final List< YouTubeVideo > found = YouTubeCalls.find( body );
        assertEquals( 2, found.size() );
        assertEquals( "First", found.get( 0 ).title() );
        assertEquals( "Second, with {braces}", found.get( 1 ).title() );
        assertEquals( 42, found.get( 1 ).start() );
    }

    @Test
    void ignoresFencedAndInlineCode() {
        final String body = "```\n[{YouTube id='dQw4w9WgXcQ' title='Fenced'}]()\n```\n"
                + "~~~\n[{YouTube id='dQw4w9WgXcQ' title='Tilde'}]()\n~~~\n"
                + "Use `[{YouTube id='dQw4w9WgXcQ' title='Inline'}]()` like so.\n"
                + "[{YouTube id='abcdefghijk' title='Real'}]()\n";
        final List< YouTubeVideo > found = YouTubeCalls.find( body );
        assertEquals( 1, found.size() );
        assertEquals( "Real", found.get( 0 ).title() );
    }

    @Test
    void skipsMalformedCalls() {
        final String body = "[{YouTube id='short' title='Bad id'}]()\n[{YouTube id='dQw4w9WgXcQ'}]()\n"
                + "[{YouTube id='dQw4w9WgXcQ' title='Ok'}]()\n[{Other id='dQw4w9WgXcQ' title='Nope'}]()\n";
        final List< YouTubeVideo > found = YouTubeCalls.find( body );
        assertEquals( 1, found.size() );
        assertEquals( "Ok", found.get( 0 ).title() );
    }

    @Test
    void nullAndEmptyBodiesYieldNothing() {
        assertTrue( YouTubeCalls.find( null ).isEmpty() );
        assertTrue( YouTubeCalls.find( "" ).isEmpty() );
    }
}
