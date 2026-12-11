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
package com.wikantik.parser.markdown;

import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.ContextEnum;
import com.wikantik.api.spi.Wiki;
import com.wikantik.render.RenderingManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Bug hunt P6: {@code [text](ExistingPage#anchor)} must resolve against the page, keeping the fragment in the href. */
class AnchorLinkResolutionTest {

    private TestEngine engine;

    @BeforeEach
    void boot() throws Exception {
        engine = TestEngine.build( TestEngine.with( "wikantik.renderingManager.markupParser", MarkdownParser.class.getName() ) );
        engine.saveText( "AnchorTarget", "# Target\n\n## Foo Bar\n\nbody" );
    }

    @AfterEach
    void tearDown() {
        engine.stop();
    }

    private String render( final String text ) throws Exception {
        final Context ctx = Wiki.context().create( engine, HttpMockFactory.createHttpRequest(), Wiki.contents().page( engine, "AnchorSource" ) );
        ctx.setRequestContext( ContextEnum.PAGE_VIEW.getRequestContext() );
        return engine.getManager( RenderingManager.class ).textToHTML( ctx, text );
    }

    @Test
    void anchorLinkToExistingPageIsNotACreatePageLink() throws Exception {
        final String html = render( "[x](AnchorTarget#foo-bar)" );
        assertFalse( html.contains( "createpage" ), html );
        assertFalse( html.contains( "Create" ), html );
        assertTrue( html.contains( "AnchorTarget#foo-bar\"" ), html );
        assertFalse( html.contains( "section-" ), html );
        final String target = render( "## Foo Bar\n\nbody" );
        assertTrue( target.contains( "id=\"foo-bar\"" ), "the fragment must be an id the target renders: " + target );
    }

    @Test
    void anchorLinkToMissingPageIsStillACreatePageLink() throws Exception {
        final String html = render( "[x](NoSuchAnchorPage#foo-bar)" );
        assertTrue( html.contains( "createpage" ), html );
    }
}
