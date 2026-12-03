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

import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;

import java.io.IOException;

/**
 * Holds back the redirect pac4j writes during the SSO callback, so the servlet can add the remember-me cookie to the
 * response before the redirect leaves. pac4j's {@code JEEHttpActionAdapter} turns a {@code FoundAction} or
 * {@code SeeOtherAction} into {@code response.setStatus(code)} plus {@code response.setHeader("Location", ...)}
 * (via {@code JEEContext.setResponseHeader}); it never calls {@code sendRedirect}. This wrapper holds exactly those:
 * {@code setStatus} to a 3xx code and the {@code Location} header, and also {@code sendRedirect} for any other caller.
 * Everything else, including a content body, passes straight through.
 * <p>
 * {@link #release()} replays what was held on the wrapped response; skipping it discards the redirect.
 * </p>
 */
final class HeldRedirectResponse extends HttpServletResponseWrapper {

    private static final String LOCATION = "Location";

    private String redirectUrl;
    private int heldStatus;
    private String heldLocation;

    HeldRedirectResponse( final HttpServletResponse response ) {
        super( response );
    }

    @Override
    public void sendRedirect( final String location ) {
        redirectUrl = location;
    }

    @Override
    public void setStatus( final int sc ) {
        if( sc >= 300 && sc < 400 ) {
            heldStatus = sc;
        } else {
            super.setStatus( sc );
        }
    }

    @Override
    public void setHeader( final String name, final String value ) {
        if( LOCATION.equalsIgnoreCase( name ) ) {
            heldLocation = value;
        } else {
            super.setHeader( name, value );
        }
    }

    @Override
    public void addHeader( final String name, final String value ) {
        if( LOCATION.equalsIgnoreCase( name ) ) {
            heldLocation = value;
        } else {
            super.addHeader( name, value );
        }
    }

    /** True when a redirect (a {@code sendRedirect}, or a 3xx status with a {@code Location}) is being held. */
    boolean holdsRedirect() {
        return redirectUrl != null || heldStatus != 0 || heldLocation != null;
    }

    /** Replays the held redirect on the wrapped response; a no-op when none is held. */
    void release() throws IOException {
        final HttpServletResponse real = ( HttpServletResponse ) getResponse();
        if( redirectUrl != null ) {
            real.sendRedirect( redirectUrl );
        } else {
            if( heldStatus != 0 ) {
                real.setStatus( heldStatus );
            }
            if( heldLocation != null ) {
                real.setHeader( LOCATION, heldLocation );
            }
        }
    }
}
