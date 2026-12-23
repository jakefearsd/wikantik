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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ControllerMethodsTest {

    @RequestMapping( { "/a", "/a/**", "/b.xml" } )
    static class Reads extends HttpController {
        @GetMapping
        protected void doGet( final HttpServletRequest request, final HttpServletResponse response ) {
            // only declared
        }
    }

    @Test
    void eachHttpMethodHasItsMethodAndHeadGoesWithGet() {
        final ControllerMethods methods = ControllerMethods.of( Reads.class );
        assertEquals( "doGet", methods.answering( "GET" ).getName() );
        assertEquals( "doGet", methods.answering( "HEAD" ).getName() );
        for ( final String other : List.of( "POST", "OPTIONS", "PROPFIND", "get", "" ) ) {
            assertEquals( "otherMethod", methods.answering( other ).getName(), other );
        }
        assertEquals( Set.of( RequestMethod.GET ), methods.httpMethods() );
    }

    @Test
    void headWithoutGetIsAnotherMethod() {
        assertEquals( "otherMethod", ControllerMethods.of( HttpController.class ).answering( "HEAD" ).getName() );
    }

    @Test
    void anOverridingMethodKeepsTheMappingOfTheOneItOverrides() {
        final HttpController changed = new Reads() {
            @Override
            protected void doGet( final HttpServletRequest request, final HttpServletResponse response ) {
                // only declared
            }
        };
        assertEquals( changed.getClass(), ControllerMethods.of( changed.getClass() ).answering( "GET" ).getDeclaringClass() );
    }

    @Test
    void urlsBecomeTheContainersPatterns() {
        assertEquals( List.of( "/a", "/a/*", "/b.xml" ), ControllerMethods.urlPatterns( Reads.class ) );
    }

    @RequestMapping
    static class NoUrl extends HttpController { }

    @RequestMapping( "/a/{id}" )
    static class Variable extends HttpController { }

    @RequestMapping( "/a/*/b" )
    static class Inner extends HttpController { }

    @RequestMapping( "/" )
    static class Root extends HttpController { }

    @RequestMapping( "/**" )
    static class All extends HttpController { }

    @RequestMapping( "/a/" )
    static class TrailingSlash extends HttpController { }

    @RequestMapping( "a" )
    static class Relative extends HttpController { }

    @ParameterizedTest
    @ValueSource( classes = { HttpController.class, NoUrl.class, Variable.class, Inner.class, Root.class, All.class,
            TrailingSlash.class, Relative.class } )
    void aUrlTheContainerCannotMatchIsRefused( final Class< ? > controller ) {
        assertTrue( assertThrows( IllegalStateException.class, () -> ControllerMethods.urlPatterns( controller ) )
                .getMessage().contains( controller.getName() ) );
    }

    static class TwoForGet extends Reads {
        @GetMapping
        protected void again( final HttpServletRequest request, final HttpServletResponse response ) {
            // only declared
        }
    }

    static class OtherParameters extends HttpController {
        @PostMapping
        protected void doPost( final HttpServletRequest request ) {
            // only declared
        }
    }

    static class UrlOnMethod extends HttpController {
        @GetMapping( "/c" )
        protected void doGet( final HttpServletRequest request, final HttpServletResponse response ) {
            // only declared
        }
    }

    static class UnmappedHandler extends HttpController {
        protected void doPut( final HttpServletRequest request, final HttpServletResponse response ) {
            // only declared
        }
    }

    static class NoOtherMethod { }

    @ParameterizedTest
    @ValueSource( classes = { TwoForGet.class, OtherParameters.class, UrlOnMethod.class, UnmappedHandler.class, NoOtherMethod.class } )
    void aControllerThatCouldNotAnswerIsRefused( final Class< ? > controller ) {
        assertThrows( IllegalStateException.class, () -> ControllerMethods.of( controller ) );
    }
}
