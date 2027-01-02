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
package com.wikantik.boot;

import com.wikantik.auth.sso.SSOCallbackServlet;
import com.wikantik.auth.sso.SSORedirectServlet;
import com.wikantik.auth.sso.SsoBackChannelLogoutServlet;
import com.wikantik.auth.sso.StaffSignedOutServlet;
import com.wikantik.rest.JsonErrorServlet;
import jakarta.servlet.Servlet;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletRegistration;

import java.util.Set;

/**
 * The few servlets that are not controllers ({@link WikiControllers}), except those the MCP and tool servers' own
 * listeners add.
 *
 * <p>{@code ContainerSurfaceTest} compares the result with {@code src/main/surface/container-surface.json}; an intended
 * change edits both.</p>
 */
final class WikiServlets {

    private WikiServlets() {
    }

    static void register( final ServletContext context ) {
        singleSignOn( context );
        // Error pages as JSON, for clients that must never see the container's HTML. A servlet, because the container
        // comes here also when no controller has run.
        add( context, "JsonErrorServlet", JsonErrorServlet.class, "/api-error" );
    }

    private static void singleSignOn( final ServletContext context ) {
        add( context, "SSORedirectServlet", SSORedirectServlet.class, "/sso/login", "/sso/staff/login" );
        add( context, "SSOCallbackServlet", SSOCallbackServlet.class, "/sso/callback", "/sso/staff/callback" );
        add( context, "StaffSignedOutServlet", StaffSignedOutServlet.class, "/sso/staff/signed-out" );
        add( context, "SsoBackChannelLogoutServlet", SsoBackChannelLogoutServlet.class, "/sso/backchannel" );
    }

    /** Created at the first request, and synchronous. */
    private static void add( final ServletContext context, final String name,
                             final Class< ? extends Servlet > type, final String... patterns ) {
        final ServletRegistration.Dynamic servlet = context.addServlet( name, type );
        if ( servlet == null ) {
            throw new IllegalStateException( "Servlet registered twice: " + name );
        }
        final Set< String > taken = servlet.addMapping( patterns );
        if ( !taken.isEmpty() ) {
            throw new IllegalStateException( name + " cannot answer " + taken + ": another servlet already does" );
        }
    }
}
