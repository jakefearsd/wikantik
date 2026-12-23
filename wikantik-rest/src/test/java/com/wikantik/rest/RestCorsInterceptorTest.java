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
package com.wikantik.rest;

import com.wikantik.http.mvc.HttpController;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.web.method.HandlerMethod;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

class RestCorsInterceptorTest {

    private final HttpServletRequest request = mock( HttpServletRequest.class );
    private final HttpServletResponse response = mock( HttpServletResponse.class );

    private void before( final Object handler ) {
        assertTrue( new RestCorsInterceptor().preHandle( request, response, handler ), "the request goes on" );
    }

    @Test
    void aRestResourceSetsItsHeadersWhateverTheMethod() throws Exception {
        final RestServletBase resource = spy( new RestServletBase( null ) { } );
        before( new HandlerMethod( resource, HttpController.class.getDeclaredMethod(
                "otherMethod", HttpServletRequest.class, HttpServletResponse.class ) ) );
        verify( resource ).setCorsHeaders( request, response );
    }

    @Test
    void otherControllersGetNone() throws Exception {
        before( new HandlerMethod( new HttpController() { }, HttpController.class.getDeclaredMethod(
                "otherMethod", HttpServletRequest.class, HttpServletResponse.class ) ) );
        before( new Object() );
        verify( response, never() ).setHeader( any(), any() );
        verify( response, never() ).addHeader( any(), any() );
    }
}
