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
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerExecutionChain;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Finds the controller for the url-pattern the container has matched, and its method for the request's HTTP method.
 *
 * <p>Spring's own {@code RequestMappingHandlerMapping} is not used because it answers differently from the servlets the
 * controllers were: it matches the address as the client wrote it, where Tomcat first removes {@code ;} parameters,
 * doubled slashes and {@code ..}, and it answers {@code OPTIONS}, cross-origin preflights and wrong methods itself. The
 * dispatcher servlet is registered for exactly the controllers' patterns, so the container's choice is the answer, and
 * {@code getServletPath()} and {@code getPathInfo()} are what they always were.</p>
 *
 * <p>Controllers are looked up when a request needs them, not before.</p>
 */
public final class ControllerMapping implements HandlerMapping {

    private record Target( String bean, ControllerMethods methods ) { }

    private final ListableBeanFactory beans;
    private final HandlerInterceptor[] interceptors;
    private final Map< String, Target > byPattern = new HashMap<>();

    /** @param beans holds the controllers, each annotated with {@link RestController} */
    public ControllerMapping( final ListableBeanFactory beans, final HandlerInterceptor... interceptors ) {
        this.beans = beans;
        this.interceptors = interceptors.clone();
        for ( final String name : beans.getBeanNamesForAnnotation( RestController.class ) ) {
            final Class< ? > type = beans.getType( name, false );
            final Target target = new Target( name, ControllerMethods.of( type ) );
            for ( final String pattern : ControllerMethods.urlPatterns( type ) ) {
                final Target other = byPattern.put( pattern, target );
                if ( other != null ) {
                    throw new IllegalStateException( name + " and " + other.bean() + " both answer " + pattern );
                }
            }
        }
    }

    @Override
    public HandlerExecutionChain getHandler( final HttpServletRequest request ) {
        final Target target = byPattern.get( request.getHttpServletMapping().getPattern() );
        if ( target == null ) {
            return null;
        }
        final Method method = target.methods().answering( request.getMethod() );
        return new HandlerExecutionChain( new HandlerMethod( beans.getBean( target.bean() ), method ), interceptors );
    }

    /** What the controller with this url-pattern declares; empty when there is none. */
    public Optional< ControllerMethods > methods( final String urlPattern ) {
        return Optional.ofNullable( byPattern.get( urlPattern ) ).map( Target::methods );
    }

    /** The url-patterns of all controllers. */
    public List< String > urlPatterns() {
        return List.copyOf( byPattern.keySet() );
    }
}
