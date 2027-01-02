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
package com.wikantik.auth.login;

import org.apache.logging.log4j.LogManager;
import com.wikantik.auth.SessionTag;
import org.apache.logging.log4j.Logger;
import com.wikantik.api.core.Engine;
import com.wikantik.auth.NoSuchPrincipalException;
import com.wikantik.auth.WikiPrincipal;
import com.wikantik.auth.subsystem.AuthSubsystemBridge;

import javax.security.auth.callback.Callback;
import javax.security.auth.callback.UnsupportedCallbackException;
import javax.security.auth.login.FailedLoginException;
import javax.security.auth.login.LoginException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.security.Principal;

/**
 * <p>
 * Logs in a user by extracting authentication data from an Http servlet
 * session. First, the module tries to extract a Principal object out of the
 * request directly using the servlet requests's <code>getUserPrincipal()</code>
 * method. If one is found, authentication succeeds. If there is no
 * Principal in the request, try calling <code>getRemoteUser()</code>. If
 * the <code>remoteUser</code> exists but the UserDatabase can't find a matching
 * profile, a generic WikiPrincipal is created with this value. If neither
 * <code>userPrincipal</code> nor <code>remoteUser</code> exist in the request, the login fails.
 * </p>
 * <p>
 * The container's assertion is trusted for identity, but not for account state: when the engine is available and
 * the user database holds a profile for the login name, a locked account is refused. A name with no local profile
 * is accepted on the container's word.
 * </p>
 * <p>
 * This module must be used with a CallbackHandler that supports the following
 * Callback types:
 * </p>
 * <ol>
 * <li>{@link HttpRequestCallback} - supplies the Http request object, from
 * which the getRemoteUser and getUserPrincipal are extracted</li>
 * <li>{@link UserDatabaseCallback} - supplies the user database for looking up
 * the value of getRemoteUser</li>
 * </ol>
 * <p>
 * After authentication, the Subject will contain the Principal that
 * represents the logged-in user.</p>
 *
 * @since 2.3
 */
public class WebContainerLoginModule extends AbstractLoginModule {

    protected static final Logger LOG = LogManager.getLogger( WebContainerLoginModule.class );

    /**
     * Logs in the user.
     * @see javax.security.auth.spi.LoginModule#login()
     * 
     * @return {@inheritDoc}
     * @throws LoginException {@inheritDoc}
     */
    @Override
    public boolean login() throws LoginException
    {
        final HttpRequestCallback rcb = new HttpRequestCallback();
        final WikiEngineCallback ecb = new WikiEngineCallback();
        final Callback[] callbacks = { rcb, ecb };
        final String userId;

        try
        {
            // First, try to extract a Principal object out of the request
            // directly. If we find one, we're done.
            handler.handle( callbacks );
            final HttpServletRequest request = rcb.getRequest();
            if ( request == null ) {
                throw new LoginException( "No Http request supplied." );
            }
            final HttpSession session = request.getSession(false);
            final String sid = SessionTag.of( session );
            Principal principal = request.getUserPrincipal();
            if ( principal == null ) {
                // If no Principal in request, try the remoteUser
                LOG.debug( "No userPrincipal found for session {}", sid);
                userId = request.getRemoteUser();
                if ( userId == null ) {
                    LOG.debug( "No remoteUser found for session {}", sid);
                    throw new FailedLoginException( "No remote user found" );
                }
                principal = new WikiPrincipal( userId, WikiPrincipal.LOGIN_NAME );
            }

            // Reject authentication for a locally-known locked/deactivated account.
            // A missing local profile (container identity with no users row) is not
            // rejected — match the best-effort posture of this module.
            final Engine engine = ecb.getEngine();
            if( engine != null ) {
                final com.wikantik.auth.user.UserDatabase userDb =
                    AuthSubsystemBridge.fromLegacyEngine( engine ).users().getUserDatabase();
                if( userDb != null ) {
                    try {
                        final com.wikantik.auth.user.UserProfile wikiProfile =
                            userDb.findByLoginName( principal.getName() );
                        if( wikiProfile.isLocked() ) {
                            LOG.warn( "Container login rejected: account is locked for user '{}'",
                                      principal.getName() );
                            throw new FailedLoginException( "Account is locked." );
                        }
                    } catch( final NoSuchPrincipalException e ) {
                        LOG.debug( "Container lock check: no local profile for '{}'; proceeding on container assertion",
                                   principal.getName() );
                    }
                }
            } else {
                LOG.debug( "Container lock check: engine unavailable; proceeding on container assertion" );
            }

            LOG.debug("Logged in container principal {}.", principal.getName() );
            principals.add( principal );

            return true;
        } catch( final IOException e ) {
            LOG.error( "IOException: {}", e.getMessage() );
            return false;
        } catch( final UnsupportedCallbackException e ) {
            LOG.error( "UnsupportedCallbackException: {}", e.getMessage() );
            return false;
        }
    }
}
