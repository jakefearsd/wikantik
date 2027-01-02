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

import com.wikantik.api.core.Engine;
import com.wikantik.api.spi.Wiki;
import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;

/**
 * {@code /sso/staff/signed-out}: the staff provider sends the browser back here after a sign-out, and it goes on to the
 * readers' provider when there is a session to end too, else to the front page.
 */
public class StaffSignedOutServlet extends HttpServlet {

    private static final long serialVersionUID = 1L;

    private transient Engine engine;

    @Override
    public void init( final ServletConfig config ) throws ServletException {
        super.init( config );
        engine = Wiki.engine().find( config.getServletContext(), null );
    }

    @Override
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response ) throws IOException {
        response.setHeader( "Cache-Control", "no-store" );
        final SSOConfig config = SSOConfigHolder.getConfig( engine );
        if( config == null || config.staff().isEmpty() ) {
            response.sendError( HttpServletResponse.SC_NOT_FOUND, "There is no sign-in of its own for staff." );
            return;
        }
        response.sendRedirect( config.staff().get().goOnFrom( request.getParameter( "state" ) ).orElse( request.getContextPath() + "/" ) );
    }
}
