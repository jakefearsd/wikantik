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

import com.wikantik.TestEngine;
import com.wikantik.api.core.Engine;
import com.wikantik.http.mvc.ControllerAdapter;
import com.wikantik.http.mvc.ControllerMethods;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.web.method.HandlerMethod;

import java.io.IOException;
import java.lang.reflect.Method;
import java.util.function.Function;

/**
 * Shared scaffolding for the tests of wikantik-rest's controllers.
 *
 * <p>Intended use is the <b>per-class engine</b> lifecycle (one full engine boot per test
 * class instead of one per test method — the engine boot is ~250-400&nbsp;ms, which dominated
 * this module's runtime):</p>
 *
 * <pre>{@code
 * static TestEngine engine;
 * static PageResource servlet;
 *
 * @BeforeAll
 * static void startEngine() throws Exception {
 *     engine = TestEngine.build();
 *     servlet = RestTestSupport.initServlet( PageResource::new, engine );
 * }
 *
 * @AfterAll
 * static void stopEngine() {
 *     engine.stop();
 * }
 * }</pre>
 *
 * <p><b>Per-class engine audit checklist</b> — before migrating a class from a
 * {@code @BeforeEach} engine, confirm each point or keep the per-method lifecycle:</p>
 * <ol>
 *   <li>Fixture pages/users use per-test-unique names, or are removed in
 *       {@code @AfterEach} via {@link TestEngine#deleteQuietly(String...)}.</li>
 *   <li>No test mutates engine-global state ({@code setManager}, plugin enablement,
 *       system properties) without restoring it.</li>
 *   <li>Tests that must be anonymous build their request with
 *       {@code HttpMockFactory.createIsolatedHttpRequest(...)} — with a shared engine, any
 *       earlier {@code saveText()}/{@code adminSession()} authenticates the shared
 *       {@code HttpMockFactory.SHARED_SESSION_ID} for the rest of the class.</li>
 *   <li>No test asserts absolute engine-wide counts (page totals, session counts) that
 *       earlier tests in the class could shift.</li>
 * </ol>
 */
public final class RestTestSupport {

    private RestTestSupport() {
    }

    /** Constructs a controller for the engine. */
    public static < T extends RestServletBase > T initServlet( final Function< Engine, T > constructor, final Engine engine ) {
        return constructor.apply( engine );
    }

    /**
     * Answers a request as the dispatcher does: the CORS headers first, then the controller's method for the request's
     * HTTP method. For tests of what happens around {@code doGet} and its siblings.
     */
    public static void service( final RestServletBase controller, final HttpServletRequest request,
                                final HttpServletResponse response ) throws ServletException, IOException {
        final Method method = ControllerMethods.of( controller.getClass() ).answering( request.getMethod() );
        new RestCorsInterceptor().preHandle( request, response, new HandlerMethod( controller, method ) );
        try {
            ControllerAdapter.call( controller, method, request, response );
        } catch ( final ServletException | IOException | RuntimeException | Error e ) {
            throw e;
        } catch ( final Throwable e ) {
            throw new AssertionError( "a controller cannot throw this", e );
        }
    }
}
