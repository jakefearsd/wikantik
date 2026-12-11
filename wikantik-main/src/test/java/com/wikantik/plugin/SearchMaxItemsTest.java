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

import com.wikantik.TestEngine;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.Page;
import com.wikantik.api.search.SearchResult;
import com.wikantik.api.spi.Wiki;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The Search plugin's {@code max} parameter is an upper bound on rendered rows. */
class SearchMaxItemsTest {

    private static SearchResult result( final Page page ) {
        return new SearchResult() {
            @Override public Page getPage() { return page; }
            @Override public int getScore() { return 1; }
            @Override public String[] getContexts() { return new String[ 0 ]; }
        };
    }

    @Test
    void maxLimitsRenderedRowsToExactlyMax() throws Exception {
        final TestEngine engine = TestEngine.build();
        try {
            final Context ctx = Wiki.context().create( engine, Wiki.contents().page( engine, "SearchMaxHost" ) );
            final List< SearchResult > results = new ArrayList<>();
            for( int i = 0; i < 5; i++ ) {
                results.add( result( Wiki.contents().page( engine, "Hit" + i ) ) );
            }
            ctx.setVariable( "stored", results );

            final String html = new Search().execute( ctx, Map.of( "set", "stored", "max", "2" ) );

            // one header row plus exactly two result rows
            assertEquals( 3, html.split( "<tr", -1 ).length - 1, html );
        } finally {
            engine.stop();
        }
    }
}
