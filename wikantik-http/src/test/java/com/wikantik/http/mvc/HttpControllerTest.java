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
package com.wikantik.http.mvc;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The whole answers, from the container, are in wikantik-war's ControllerParityTest. The mocks are to the container what
 * a request wrapped by a filter is, so it lists TRACE too.
 */
class HttpControllerTest {

    static class Some extends HttpController {
        @DeleteMapping
        protected void doDelete( final HttpServletRequest request, final HttpServletResponse response ) {
            // only declared
        }

        @PatchMapping
        protected void doPatch( final HttpServletRequest request, final HttpServletResponse response ) {
            // only declared
        }

        @GetMapping
        protected void doGet( final HttpServletRequest request, final HttpServletResponse response ) {
            // only declared
        }
    }

    private static HttpServletResponse answer( final HttpController controller, final String method, final String protocol )
            throws Exception {
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getMethod() ).thenReturn( method );
        when( request.getProtocol() ).thenReturn( protocol );
        final HttpServletResponse response = mock( HttpServletResponse.class );
        controller.otherMethod( request, response );
        return response;
    }

    @Test
    void aMethodWithoutAnswerIs405AndNamesTheOthersInTheContainersOrder() throws Exception {
        final HttpServletResponse response = answer( new Some(), "POST", "HTTP/1.1" );
        verify( response ).setHeader( "Allow", "GET, HEAD, PATCH, DELETE, OPTIONS, TRACE" );
        verify( response ).sendError( eq( 405 ), anyString() );
    }

    @Test
    void anOldClientGets400WithoutAllow() throws Exception {
        for ( final String protocol : new String[] { "HTTP/1.0", "HTTP/0.9" } ) {
            final HttpServletResponse response = answer( new Some(), "PUT", protocol );
            verify( response, never() ).setHeader( eq( "Allow" ), any() );
            verify( response ).sendError( eq( 400 ), anyString() );
        }
    }

    @Test
    void anUnknownMethodIs501() throws Exception {
        final HttpServletResponse response = answer( new Some(), "PROPFIND", "HTTP/1.1" );
        verify( response, never() ).setHeader( eq( "Allow" ), any() );
        verify( response ).sendError( eq( 501 ), anyString() );
    }

    @Test
    void headIsRefusedWhereThereIsNoGet() throws Exception {
        final HttpServletResponse response = answer( new HttpController() { }, "HEAD", "HTTP/1.1" );
        verify( response ).setHeader( "Allow", "OPTIONS, TRACE" );
        verify( response ).sendError( eq( 405 ), anyString() );
    }

    @Test
    void optionsTellsTheMethodsAndNothingElse() throws Exception {
        final HttpServletResponse response = answer( new Some(), "OPTIONS", "HTTP/1.0" );
        verify( response ).setHeader( "Allow", "GET, HEAD, PATCH, DELETE, OPTIONS, TRACE" );
        verify( response, never() ).sendError( anyInt(), anyString() );
    }
}
