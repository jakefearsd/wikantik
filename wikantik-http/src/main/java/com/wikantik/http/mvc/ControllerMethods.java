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
import org.springframework.core.MethodIntrospector;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** What a controller class declares with {@link RequestMapping}: its URLs, and which of its methods answers which HTTP method. */
public final class ControllerMethods {

    private static final String BELOW = "/**";
    private static final Class< ? >[] PARAMETERS = { HttpServletRequest.class, HttpServletResponse.class };
    private static final Set< String > HANDLER_NAMES =
            Set.of( "doGet", "doHead", "doPost", "doPut", "doPatch", "doDelete", "doOptions" );

    private final Map< String, Method > byHttpMethod = new HashMap<>();
    private final Method otherwise;

    private ControllerMethods( final Class< ? > controller ) {
        final Map< Method, RequestMapping > mapped = MethodIntrospector.selectMethods( controller,
                ( MethodIntrospector.MetadataLookup< RequestMapping > ) m ->
                        AnnotatedElementUtils.findMergedAnnotation( m, RequestMapping.class ) );
        Method any = null;
        for ( final Map.Entry< Method, RequestMapping > e : mapped.entrySet() ) {
            final Method method = e.getKey();
            if ( !Arrays.equals( method.getParameterTypes(), PARAMETERS ) ) {
                throw new IllegalStateException( method + " must take the request and the response, and nothing else" );
            }
            if ( e.getValue().path().length > 0 ) {
                throw new IllegalStateException( method + " has a URL of its own; URLs belong on the class" );
            }
            if ( e.getValue().method().length == 0 ) {
                any = method;
            }
            for ( final RequestMethod verb : e.getValue().method() ) {
                final Method other = byHttpMethod.put( verb.name(), method );
                if ( other != null ) {
                    throw new IllegalStateException( method + " and " + other + " both answer " + verb );
                }
            }
        }
        if ( any == null ) {
            throw new IllegalStateException( controller + " has no answer to other HTTP methods; extend HttpController" );
        }
        this.otherwise = any;
        refuseUnmapped( controller, mapped.keySet() );
    }

    /** A {@code doGet} without its annotation would never be called, and its URL would answer 405. */
    private static void refuseUnmapped( final Class< ? > controller, final Set< Method > mapped ) {
        final Set< Method > handlers = MethodIntrospector.selectMethods( controller, ( ReflectionUtils.MethodFilter ) m ->
                HANDLER_NAMES.contains( m.getName() ) && Arrays.equals( m.getParameterTypes(), PARAMETERS ) );
        handlers.stream().filter( m -> !mapped.contains( m ) ).findFirst().ifPresent( m -> {
            throw new IllegalStateException( m + " needs the annotation of its HTTP method, such as @GetMapping" );
        } );
    }

    public static ControllerMethods of( final Class< ? > controller ) {
        return new ControllerMethods( controller );
    }

    /** The method that answers {@code httpMethod}; never null. */
    public Method answering( final String httpMethod ) {
        final Method own = byHttpMethod.get( httpMethod );
        if ( own != null ) {
            return own;
        }
        return RequestMethod.HEAD.name().equals( httpMethod )
                ? byHttpMethod.getOrDefault( RequestMethod.GET.name(), otherwise ) : otherwise;
    }

    /** The HTTP methods this controller has a method of its own for. */
    public Set< RequestMethod > httpMethods() {
        return byHttpMethod.keySet().stream().map( RequestMethod::valueOf ).collect( Collectors.toSet() );
    }

    /**
     * The controller's URLs as the container's url-patterns: Spring's {@code /x/**} is the servlet API's {@code /x/*}.
     *
     * @throws IllegalStateException if the class names no URL, or one that a container cannot match
     */
    public static List< String > urlPatterns( final Class< ? > controller ) {
        final RequestMapping mapping = AnnotatedElementUtils.findMergedAnnotation( controller, RequestMapping.class );
        if ( mapping == null || mapping.path().length == 0 ) {
            throw new IllegalStateException( controller + " needs @RequestMapping with its URLs" );
        }
        return Arrays.stream( mapping.path() ).map( path -> {
            final boolean prefix = path.endsWith( BELOW );
            final String fixed = prefix ? path.substring( 0, path.length() - BELOW.length() ) : path;
            if ( !fixed.startsWith( "/" ) || fixed.length() == 1 || fixed.matches( ".*([*?{]|/$).*" ) ) {
                throw new IllegalStateException( controller + ": the container cannot match " + path
                        + "; use a fixed path, or a fixed path followed by " + BELOW );
            }
            return prefix ? fixed + "/*" : fixed;
        } ).toList();
    }
}
