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
package com.wikantik.war;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The work-management feature is gone: {@code web.xml} must not route, filter or listen for any of it. */
class WorkRemovedTest {

    private static Document web() throws Exception {
        final DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware( false );
        return f.newDocumentBuilder().parse( Files.newInputStream( Path.of( "src", "main", "webapp", "WEB-INF", "web.xml" ) ) );
    }

    private static List< String > texts( final String tag ) throws Exception {
        final NodeList nl = web().getElementsByTagName( tag );
        final List< String > out = new ArrayList<>();
        for ( int i = 0; i < nl.getLength(); i++ ) {
            out.add( nl.item( i ).getTextContent().trim() );
        }
        return out;
    }

    @Test
    void noUrlPatternRoutesWork() throws Exception {
        final List< String > patterns = texts( "url-pattern" );
        assertFalse( patterns.isEmpty(), "no url-pattern parsed from web.xml: the absence check below would prove nothing" );
        for ( final String p : patterns ) {
            for ( final String prefix : new String[] { "/api/work", "/work-mcp", "/work" } ) {
                assertTrue( !p.startsWith( prefix ), "url-pattern still routes work: " + p );
            }
        }
    }

    @Test
    void noWorkClassIsRegistered() throws Exception {
        for ( final String tag : new String[] { "servlet-class", "filter-class", "listener-class" } ) {
            final List< String > classes = texts( tag );
            assertFalse( classes.isEmpty(), "no " + tag + " parsed from web.xml: the absence check below would prove nothing" );
            for ( final String c : classes ) {
                assertTrue( !c.contains( ".work." ) && !c.startsWith( "com.wikantik.rest.Work" ),
                    tag + " still names a work class: " + c );
            }
        }
    }
}
