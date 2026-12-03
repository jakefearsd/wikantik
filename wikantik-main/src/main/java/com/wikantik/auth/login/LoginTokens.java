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

import com.wikantik.WikiEngine;
import com.wikantik.api.core.Engine;
import com.wikantik.util.TextUtil;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.sql.DataSource;
import java.io.File;
import java.time.Instant;
import java.util.Optional;
import java.util.Properties;

/** Startup wiring of the {@link LoginTokenStore}: registers it on the engine and imports the old cookie files. */
public final class LoginTokens {

    private static final Logger LOG = LogManager.getLogger( LoginTokens.class );

    /** Same default as the login module's cookie expiry. */
    private static final int DEFAULT_EXPIRY_DAYS = 14;

    private LoginTokens() { }

    /**
     * Builds and registers the store, then imports the leftover file-based records. With no datasource there is
     * no store (remember-me is off) and nothing is registered.
     */
    public static Optional< LoginTokenStore > wire( final WikiEngine engine, final Properties props, final DataSource ds ) {
        if( ds == null ) {
            LOG.info( "remember-me is off: no database is configured" );
            return Optional.empty();
        }
        final LoginTokenStore store = new LoginTokenStore( ds );
        engine.setManager( LoginTokenStore.class, store );
        final int days = TextUtil.getIntegerProperty( props, CookieAuthenticationLoginModule.PROP_LOGIN_EXPIRY_DAYS,
                DEFAULT_EXPIRY_DAYS );
        LoginCookieFileImport.run( store, new File( engine.getWorkDir(), CookieAuthenticationLoginModule.COOKIE_DIR ),
                days, Instant.now() );
        return Optional.of( store );
    }

    /** The store wired on {@code engine}, or null when not wired or {@code engine} is not a {@link WikiEngine}. */
    public static LoginTokenStore store( final Engine engine ) {
        return engine instanceof WikiEngine we ? we.serviceRegistry().get( LoginTokenStore.class ) : null;
    }
}
