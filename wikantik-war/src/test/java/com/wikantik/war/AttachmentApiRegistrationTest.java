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
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The attachment bearer-key filter in {@code web.xml}: right after the work key filter, before the cookie filters. */
class AttachmentApiRegistrationTest {

    private static Document web() throws Exception {
        final DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        return f.newDocumentBuilder().parse( Files.newInputStream( Path.of( "src", "main", "webapp", "WEB-INF", "web.xml" ) ) );
    }

    private static List< Element > list( final NodeList nl ) {
        final List< Element > out = new ArrayList<>();
        for ( int i = 0; i < nl.getLength(); i++ ) {
            out.add( ( Element ) nl.item( i ) );
        }
        return out;
    }

    private static String text( final Element e, final String tag ) {
        return e.getElementsByTagName( tag ).item( 0 ).getTextContent().trim();
    }

    @Test
    void theFilterFollowsTheWorkKeyFilterAndPrecedesTheCookieFilters() throws Exception {
        final List< String > order = new ArrayList<>();
        for ( final Element m : list( web().getElementsByTagName( "filter-mapping" ) ) ) {
            order.add( text( m, "filter-name" ) );
        }
        final int work = order.indexOf( "WorkApiKeyFilter" );
        assertTrue( work >= 0 );
        assertEquals( "AttachmentApiKeyFilter", order.get( work + 1 ), order.toString() );
        assertTrue( order.indexOf( "RememberMeAuthFilter" ) > work + 1 );
        assertTrue( order.indexOf( "MustChangePasswordFilter" ) > work + 1 );
    }

    @Test
    void theFilterIsMappedToAttachmentsOnlyAndIsAsyncSupported() throws Exception {
        boolean mapped = false;
        for ( final Element m : list( web().getElementsByTagName( "filter-mapping" ) ) ) {
            if ( "AttachmentApiKeyFilter".equals( text( m, "filter-name" ) ) ) {
                assertEquals( 1, m.getElementsByTagName( "url-pattern" ).getLength() );
                assertEquals( "/api/attachments/*", text( m, "url-pattern" ) );
                mapped = true;
            }
        }
        assertTrue( mapped );
        for ( final Element f : list( web().getElementsByTagName( "filter" ) ) ) {
            if ( "AttachmentApiKeyFilter".equals( text( f, "filter-name" ) ) ) {
                assertEquals( "com.wikantik.rest.AttachmentApiKeyFilter", text( f, "filter-class" ) );
                assertEquals( "true", text( f, "async-supported" ) );
                return;
            }
        }
        throw new AssertionError( "AttachmentApiKeyFilter is not declared" );
    }
}
