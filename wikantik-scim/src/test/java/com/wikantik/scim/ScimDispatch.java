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
package com.wikantik.scim;

import com.wikantik.http.mvc.ControllerAdapter;
import com.wikantik.http.mvc.ControllerMethods;
import com.wikantik.http.mvc.HttpController;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** Answers a request with a controller as the dispatcher does: with its method for the request's HTTP method. */
final class ScimDispatch {

    private ScimDispatch() {
    }

    static void service( final HttpController controller, final HttpServletRequest request,
                         final HttpServletResponse response ) throws Exception {
        try {
            ControllerAdapter.call( controller, ControllerMethods.of( controller.getClass() ).answering( request.getMethod() ),
                    request, response );
        } catch ( final Exception | Error e ) {
            throw e;
        } catch ( final Throwable e ) {
            throw new AssertionError( "a controller cannot throw this", e );
        }
    }
}
