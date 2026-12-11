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
package com.wikantik.diff;

import org.junit.jupiter.api.Test;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Operator-supplied extreme values of the unchanged-context limit must not break diffing. */
class ContextualDiffProviderLimitTest {

    private static String lines( final String middle ) {
        final StringBuilder sb = new StringBuilder();
        for( int i = 0; i < 40; i++ ) {
            sb.append( i == 20 ? middle : "line " + i ).append( '\n' );
        }
        return sb.toString();
    }

    private static String diffWithLimit( final String limit ) throws Exception {
        final ContextualDiffProvider provider = new ContextualDiffProvider();
        final Properties props = new Properties();
        props.setProperty( ContextualDiffProvider.PROP_UNCHANGED_CONTEXT_LIMIT, limit );
        provider.initialize( null, props );
        return provider.makeDiffHtml( null, lines( "line 20" ), lines( "changed" ) );
    }

    @Test
    void limitOfIntegerMaxValueMeansUnlimitedContext() throws Exception {
        final String html = diffWithLimit( Integer.toString( Integer.MAX_VALUE ) );
        assertTrue( html.contains( "changed" ), html );
        assertTrue( html.contains( "line 39" ), html );
    }

    @Test
    void negativeLimitDoesNotBreakDiffing() throws Exception {
        final String html = diffWithLimit( "-5" );
        assertTrue( html.contains( "changed" ), html );
    }
}
