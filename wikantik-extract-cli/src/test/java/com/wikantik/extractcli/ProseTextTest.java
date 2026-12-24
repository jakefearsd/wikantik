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
package com.wikantik.extractcli;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** What the wiki makes of the escaped text is checked by {@code GeneratedReferencePagesRenderTest} in wikantik-main. */
class ProseTextTest {

    @Test
    void markup_mentioned_in_prose_is_escaped() {
        assertEquals( "pages\\[\\{canonical_id, title}]", ProseText.escape( "pages[{canonical_id, title}]" ) );
        assertEquals( "transclusion (!\\[[Name]])", ProseText.escape( "transclusion (![[Name]])" ) );
        assertEquals( "token @[Name]\\(user:\\<id>).", ProseText.escape( "token @[Name](user:<id>)." ) );
        assertEquals( "[see [x]]\\(there)", ProseText.escape( "[see [x]](there)" ) );
        assertEquals( "'# \\<title>' then", ProseText.escape( "'# <title>' then" ) );
        assertEquals( "ends \\</title> and \\<!-- x -->", ProseText.escape( "ends </title> and <!-- x -->" ) );
        assertEquals( "GET /pages/\\{name}", ProseText.escape( "GET /pages/{name}" ) );
        assertEquals( "envelope {\"data\": \\{...}}", ProseText.escape( "envelope {\"data\": {...}}" ) );
        assertEquals( "'\\_\\_yaml\\_\\_' for", ProseText.escape( "'__yaml__' for" ) );
        assertEquals( "/tools/\\* and import.\\*", ProseText.escape( "/tools/* and import.*" ) );
        assertEquals( "rules and %\\% comments %\\% go", ProseText.escape( "rules and %% comments %% go" ) );
        assertEquals( "a %\\% see `<title>` here %\\%`x`", ProseText.escape( "a %% see `<title>` here %%`x`" ) );
        assertEquals( "an attribute \\{title=\"x\"}", ProseText.escape( "an attribute {title=\"x\"}" ) );
    }

    @Test
    void other_text_and_code_spans_stay_as_they_are() {
        for ( final String prose : List.of( "plain text", "a snake_case_name", "{\"error\": \"x\"}", "a list[] or map[0]", "[optional] words", "1 < 2 and a <= b",
                "`[{ALLOW view Admin}]` and `<title>`", "``a ` <b>`` stays", "\\[\\{x}] \\<b> already escaped" ) ) {
            assertEquals( prose, ProseText.escape( prose ) );
        }
    }

    @Test
    void a_lone_backtick_does_not_hide_what_follows() {
        assertEquals( "a ` and \\<title>", ProseText.escape( "a ` and <title>" ) );
    }

    @Test
    void escaping_twice_changes_nothing_more() {
        final String once = ProseText.escape( "b[{x}] ![[N]] [t](u) <i> {n} * __y__ %% c %%" );
        assertEquals( once, ProseText.escape( once ) );
    }
}
