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

import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.api.core.Context;
import com.wikantik.api.exceptions.PluginException;
import com.wikantik.api.spi.Wiki;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Author-supplied parameters of InsertPage must never break the render of the host page. */
class InsertPageBoundsTest {

    private static final TestEngine engine = TestEngine.build();

    @AfterAll
    static void cleanUp() {
        engine.deleteTestPage( "InsBoundsSrc" );
        engine.deleteTestPage( "InsBoundsHost" );
        engine.stop();
    }

    private Context host() throws Exception {
        engine.saveText( "InsBoundsSrc", "[{ALLOW view All}]\n\nsome included text" );
        engine.saveText( "InsBoundsHost", "host" );
        return Wiki.context().create( engine, HttpMockFactory.createHttpRequest(),
                Wiki.contents().page( engine, "InsBoundsHost" ) );
    }

    @Test
    void negativeMaxLengthDoesNotBlowUpTheRender() throws Exception {
        final Context ctx = host();
        final String html = assertDoesNotThrow( () -> new InsertPage().execute( ctx,
                Map.of( "page", "InsBoundsSrc", "maxlength", "-5" ) ) );
        assertTrue( html.contains( "some included text" ), html );
    }

    @Test
    void failedInsertDoesNotLeaveACircularReferenceMarker() throws Exception {
        final Context ctx = host();
        try {
            new InsertPage().execute( ctx, Map.of( "page", "InsBoundsSrc", "section", "99" ) );
        } catch( final PluginException expected ) {
            // a section that does not exist is refused
        }
        final String html = new InsertPage().execute( ctx, Map.of( "page", "InsBoundsSrc" ) );
        assertFalse( html.contains( "Circular reference" ), html );
        assertTrue( html.contains( "some included text" ), html );
    }
}
