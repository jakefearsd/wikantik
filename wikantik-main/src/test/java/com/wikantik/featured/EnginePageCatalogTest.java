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

package com.wikantik.featured;

import com.wikantik.TestEngine;
import com.wikantik.api.pagegraph.PageDescriptor;
import com.wikantik.api.pagegraph.StructuralIndexService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.Optional;

import static com.wikantik.TestEngine.with;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EnginePageCatalogTest {

    private TestEngine engine;
    private EnginePageCatalog catalog;
    private StructuralIndexService index;

    @BeforeEach
    void setUp() throws Exception {
        engine = TestEngine.build( with( "wikantik.cache.enable", "false" ) );
        index = Mockito.mock( StructuralIndexService.class );
        catalog = new EnginePageCatalog( engine, index );
        engine.saveText( "FeatPlain", "Plain page." );
        engine.saveText( "FeatAcl", "[{ALLOW view Admin}]\n\nSecret page." );
        engine.saveText( "FeatDraft", "---\nstatus: Draft\n---\nNot ready." );
    }

    @AfterEach
    void tearDown() {
        for ( final String n : new String[] { "FeatPlain", "FeatAcl", "FeatDraft" } ) {
            engine.deleteTestPage( n );
        }
        engine.stop();
    }

    @Test
    void aPlainPageIsEligible() {
        assertTrue( catalog.eligible( "FeatPlain" ) );
    }

    @Test
    void anAclRestrictedPageIsNot() {
        assertFalse( catalog.eligible( "FeatAcl" ) );
    }

    @Test
    void aDraftIsNot() {
        assertFalse( catalog.eligible( "FeatDraft" ) );
    }

    @Test
    void aSystemPageIsNot() {
        assertFalse( catalog.eligible( "About" ) );
    }

    @Test
    void aMissingPageIsNot() {
        assertFalse( catalog.eligible( "NoSuchFeaturedPage" ) );
    }

    @Test
    void resolveAndCanonicalIdGoThroughTheIndex() {
        final PageDescriptor d = new PageDescriptor( "id1", "FeatPlain", "Plain", null, null, java.util.List.of(),
                java.util.List.of(), null, null, false, java.util.List.of() );
        Mockito.when( index.getByCanonicalId( "id1" ) ).thenReturn( Optional.of( d ) );
        Mockito.when( index.resolveCanonicalIdFromSlug( "FeatPlain" ) ).thenReturn( Optional.of( "id1" ) );
        assertEquals( new FeaturedPage( "id1", "FeatPlain", "Plain", "" ), catalog.resolve( "id1" ).orElseThrow() );
        assertEquals( "id1", catalog.canonicalIdOf( "FeatPlain" ).orElseThrow() );
        assertTrue( catalog.resolve( "nope" ).isEmpty() );
    }
}
