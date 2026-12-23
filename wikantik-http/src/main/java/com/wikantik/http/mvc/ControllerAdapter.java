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
import org.springframework.util.ReflectionUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerAdapter;
import org.springframework.web.servlet.ModelAndView;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * Calls a controller's method with the request and the response as they are.
 *
 * <p>Spring's own {@code RequestMappingHandlerAdapter} is not used because it puts a response of its own in between,
 * which turns a reader's closed connection into an exception that Tomcat logs as an error, and because its message
 * converters and argument binding are for controllers that do not write their answers themselves.</p>
 */
public final class ControllerAdapter implements HandlerAdapter {

    @Override
    public boolean supports( final Object handler ) {
        return handler instanceof HandlerMethod;
    }

    /** @return null: the controller has written the answer */
    @Override
    public ModelAndView handle( final HttpServletRequest request, final HttpServletResponse response, final Object handler )
            throws HandlerFailure {
        final HandlerMethod target = ( HandlerMethod ) handler;
        try {
            call( target.getBean(), target.getMethod(), request, response );
        } catch ( final Throwable e ) { // also errors: the dispatcher passes on what the controller threw
            throw new HandlerFailure( e );
        }
        return null;
    }

    /** Calls {@code method} of {@code controller}; whatever it throws comes out unchanged. */
    public static void call( final Object controller, final Method method, final HttpServletRequest request,
                             final HttpServletResponse response ) throws Throwable {
        ReflectionUtils.makeAccessible( method );
        try {
            method.invoke( controller, request, response );
        } catch ( final InvocationTargetException e ) {
            throw e.getCause();
        }
    }

    /** Carries what a controller threw past the dispatcher, which would otherwise wrap or resolve it. */
    static final class HandlerFailure extends IOException {
        private static final long serialVersionUID = 1L;

        HandlerFailure( final Throwable thrown ) {
            super( thrown );
        }
    }
}
