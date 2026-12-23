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


import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The attachment bearer-key filter in the chain: right after the Basic-auth filter, before the cookie filters. */
class AttachmentApiRegistrationTest {

    private static ContainerSurface surface() throws Exception {
        return ContainerSurface.read( ContainerSurface.INVENTORY );
    }

    @Test
    void theFilterFollowsBasicAuthAndPrecedesTheCookieFilters() throws Exception {
        final List< String > order = surface().filters().stream().filter( f -> !f.patterns().isEmpty() )
                .map( ContainerSurface.Filter::name ).toList();
        final int basic = order.indexOf( "BasicAuthFilter" );
        assertTrue( basic >= 0 );
        assertEquals( "AttachmentApiKeyFilter", order.get( basic + 1 ), order.toString() );
        assertTrue( order.indexOf( "RememberMeAuthFilter" ) > basic + 1 );
        assertTrue( order.indexOf( "MustChangePasswordFilter" ) > basic + 1 );
    }

    @Test
    void theFilterIsMappedToAttachmentsOnlyAndIsAsyncSupported() throws Exception {
        final ContainerSurface.Filter filter = surface().filter( "AttachmentApiKeyFilter" );
        if ( filter == null ) {
            throw new AssertionError( "AttachmentApiKeyFilter is not declared" );
        }
        assertTrue( !filter.patterns().isEmpty() );
        assertEquals( 1, filter.patterns().size() );
        assertEquals( "/api/attachments/*", filter.patterns().get( 0 ) );
        assertEquals( "com.wikantik.rest.AttachmentApiKeyFilter", filter.className() );
        assertTrue( filter.async() );
    }
}
