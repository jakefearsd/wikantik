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

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** P4 (bug hunt 2026-12-10): a self-referencing YAML alias is malformed frontmatter, never a cyclic structure. */
class FrontmatterParserRecursiveAliasTest {

    private static final String CYCLIC_LIST = "---\na: &a [*a]\n---\nbody";
    private static final String CYCLIC_MAP = "---\na: &a {k: *a}\n---\nbody";

    @Test
    void strictParseRejectsASelfReferencingList() {
        assertThrows( FrontmatterParseException.class, () -> FrontmatterParser.parseStrict( CYCLIC_LIST ) );
    }

    @Test
    void strictParseRejectsASelfReferencingMap() {
        assertThrows( FrontmatterParseException.class, () -> FrontmatterParser.parseStrict( CYCLIC_MAP ) );
    }

    @Test
    void relaxedParseYieldsEmptyMetadataForACyclicBlock() {
        assertTrue( FrontmatterParser.parse( CYCLIC_LIST ).metadata().isEmpty() );
        assertTrue( FrontmatterParser.parse( CYCLIC_MAP ).metadata().isEmpty() );
    }

    @Test
    void anAliasThatIsNotACycleStillParses() throws Exception {
        final ParsedPage page = FrontmatterParser.parseStrict( "---\na: &a [1, 2]\nb: *a\n---\nbody" );
        assertEquals( 2, page.metadata().size() );
    }
}
