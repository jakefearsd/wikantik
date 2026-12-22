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
package com.wikantik.api.frontmatter;

import org.junit.jupiter.api.Test;

import java.util.HashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** A frontmatter key with no value counts as absent; the other fields survive. */
class FrontmatterParserEmptyValueTest {

    private static final String TEXT = "---\ntype: article\nsummary:\ntags: [a, b]\n---\nbody";

    @Test
    void parse_emptyValueKeepsOtherFields() {
        final ParsedPage p = FrontmatterParser.parse( TEXT );
        assertEquals( "article", p.metadata().get( "type" ) );
        assertEquals( java.util.List.of( "a", "b" ), p.metadata().get( "tags" ) );
        assertFalse( p.metadata().containsKey( "summary" ) );
        assertEquals( "body", p.body() );
    }

    @Test
    void parseStrict_emptyValueDoesNotThrow() throws Exception {
        final ParsedPage p = FrontmatterParser.parseStrict( TEXT );
        assertEquals( "article", p.metadata().get( "type" ) );
        assertFalse( p.metadata().containsKey( "summary" ) );
    }

    @Test
    void parsedPage_dropsNullValuesAndKeys() {
        final HashMap< String, Object > m = new HashMap<>();
        m.put( "type", "x" );
        m.put( "summary", null );
        m.put( null, "y" );
        final ParsedPage p = new ParsedPage( m, "b" );
        assertEquals( java.util.Map.of( "type", "x" ), p.metadata() );
    }
}
