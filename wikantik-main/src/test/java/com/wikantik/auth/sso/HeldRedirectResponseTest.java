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
package com.wikantik.auth.sso;

import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.*;

class HeldRedirectResponseTest {

    @Test
    void redirectIsHeldUntilRelease() throws Exception {
        final HttpServletResponse real = mock( HttpServletResponse.class );
        final HeldRedirectResponse held = new HeldRedirectResponse( real );

        held.sendRedirect( "/wiki/Main" );

        verify( real, never() ).sendRedirect( anyString() );
        org.junit.jupiter.api.Assertions.assertTrue( held.holdsRedirect() );
        held.release();
        verify( real, times( 1 ) ).sendRedirect( "/wiki/Main" );
    }

    @Test
    void statusAndLocationHeaderAreHeldUntilRelease() throws Exception {
        final HttpServletResponse real = mock( HttpServletResponse.class );
        final HeldRedirectResponse held = new HeldRedirectResponse( real );

        held.setStatus( 302 );
        held.setHeader( "Location", "/wiki/Main" );

        verify( real, never() ).setStatus( anyInt() );
        verify( real, never() ).setHeader( eq( "Location" ), anyString() );
        held.release();
        verify( real ).setStatus( 302 );
        verify( real ).setHeader( "Location", "/wiki/Main" );
    }

    @Test
    void otherHeadersPassThrough() throws Exception {
        final HttpServletResponse real = mock( HttpServletResponse.class );
        final HeldRedirectResponse held = new HeldRedirectResponse( real );

        held.setHeader( "Cache-Control", "no-store" );
        held.setStatus( 200 );

        verify( real ).setHeader( "Cache-Control", "no-store" );
        verify( real ).setStatus( 200 );
        org.junit.jupiter.api.Assertions.assertFalse( held.holdsRedirect() );
        held.release();
        verify( real, never() ).sendRedirect( anyString() );
    }

    @Test
    void aLocationThatIsAddedIsHeldLikeOneThatIsSet() throws Exception {
        final HttpServletResponse real = mock( HttpServletResponse.class );
        final HeldRedirectResponse held = new HeldRedirectResponse( real );

        held.setStatus( 303 );
        held.addHeader( "location", "/wiki/Main" );
        held.addHeader( "Vary", "Cookie" );

        verify( real ).addHeader( "Vary", "Cookie" );
        verify( real, never() ).addHeader( eq( "location" ), anyString() );
        org.junit.jupiter.api.Assertions.assertTrue( held.holdsRedirect() );
        held.release();
        verify( real ).setHeader( "Location", "/wiki/Main" );
    }
}
