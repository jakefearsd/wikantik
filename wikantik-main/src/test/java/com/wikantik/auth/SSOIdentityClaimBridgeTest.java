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
package com.wikantik.auth;

import com.wikantik.TestEngine;
import com.wikantik.WikiEngine;
import com.wikantik.auth.sso.SSOLoginModule;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Properties;

/**
 * Verifies that {@code wikantik.sso.identityClaim} is bridged into the
 * {@link SSOLoginModule} JAAS option so that the two configuration entry points
 * are consistent. The explicit JAAS option
 * ({@code wikantik.loginModule.options.sso.identityClaim}) must still win when
 * both are set.
 *
 * @since 3.1
 */
public class SSOIdentityClaimBridgeTest {

    /**
     * When only {@code wikantik.sso.identityClaim} is set, the value must be
     * bridged into the LoginModule's {@code sso.identityClaim} option.
     */
    @Test
    public void identityClaimPropertyBridgedIntoLoginModuleOptions() throws Exception {
        final Properties props = TestEngine.getTestProperties();
        props.setProperty( "wikantik.sso.enabled", "true" );
        props.setProperty( "wikantik.sso.identityClaim", "oid" );
        props.setProperty( "wikantik.baseURL", "http://localhost:8080" );

        final WikiEngine engine = new TestEngine( props );
        final DefaultAuthenticationManager mgr =
            (DefaultAuthenticationManager) engine.getManager( AuthenticationManager.class );

        Assertions.assertEquals( "oid", mgr.loginModuleOptions.get( SSOLoginModule.OPTION_IDENTITY_CLAIM ),
            "wikantik.sso.identityClaim=oid must be bridged into loginModuleOptions" );
    }

    /**
     * When both {@code wikantik.sso.identityClaim} and the explicit JAAS option
     * {@code wikantik.loginModule.options.sso.identityClaim} are set, the explicit
     * JAAS option must win (putIfAbsent semantics).
     */
    @Test
    public void explicitJaasOptionTakesPrecedenceOverBridgedProperty() throws Exception {
        final Properties props = TestEngine.getTestProperties();
        props.setProperty( "wikantik.sso.enabled", "true" );
        props.setProperty( "wikantik.sso.identityClaim", "oid" );
        props.setProperty( "wikantik.loginModule.options.sso.identityClaim", "explicit" );
        props.setProperty( "wikantik.baseURL", "http://localhost:8080" );

        final WikiEngine engine = new TestEngine( props );
        final DefaultAuthenticationManager mgr =
            (DefaultAuthenticationManager) engine.getManager( AuthenticationManager.class );

        Assertions.assertEquals( "explicit", mgr.loginModuleOptions.get( SSOLoginModule.OPTION_IDENTITY_CLAIM ),
            "Explicit JAAS option sso.identityClaim=explicit must win over the bridged property" );
    }

    /** A setting that is not bridged is silently inert: the module would refuse every reader after a move to a broker. */
    @Test
    public void accountLinkClaimPropertyBridgedIntoLoginModuleOptions() throws Exception {
        final Properties props = TestEngine.getTestProperties();
        props.setProperty( "wikantik.sso.enabled", "true" );
        props.setProperty( "wikantik.sso.accountLinkClaim", "google_sub" );
        props.setProperty( "wikantik.baseURL", "http://localhost:8080" );

        final DefaultAuthenticationManager mgr =
            (DefaultAuthenticationManager) new TestEngine( props ).getManager( AuthenticationManager.class );

        Assertions.assertEquals( "google_sub", mgr.loginModuleOptions.get( SSOLoginModule.OPTION_LINK_CLAIM ) );
    }

    /** The browser may still hold an older remember-me cookie: a refusal must not sign that account in instead. */
    @Test
    public void aRefusedSsoSignInDoesNotFallThroughToAnotherLoginModule() throws Exception {
        final Properties props = TestEngine.getTestProperties();
        props.setProperty( "wikantik.sso.enabled", "true" );
        props.setProperty( "wikantik.cookieAuthentication", "true" );
        props.setProperty( "wikantik.baseURL", "http://localhost:8080" );
        final WikiEngine engine = new TestEngine( props );
        final java.util.List< Class< ? > > tried = new java.util.ArrayList<>();
        final DefaultAuthenticationManager mgr = new DefaultAuthenticationManager() {
            @Override
            public java.util.Set< java.security.Principal > doJAASLogin( final Class< ? extends javax.security.auth.spi.LoginModule > clazz,
                    final javax.security.auth.callback.CallbackHandler handler, final java.util.Map< String, String > options ) {
                tried.add( clazz );
                return java.util.Set.of();
            }
        };
        mgr.initialize( engine, props );
        final jakarta.servlet.http.HttpServletRequest request = com.wikantik.HttpMockFactory.createHttpRequest();
        org.mockito.Mockito.doReturn( com.wikantik.auth.sso.SsoRefusal.LOCKED )
                .when( request ).getAttribute( com.wikantik.auth.sso.SsoRefusal.REQUEST_ATTRIBUTE );

        mgr.login( request );

        Assertions.assertTrue( tried.contains( SSOLoginModule.class ) );
        Assertions.assertFalse( tried.contains( com.wikantik.auth.login.CookieAuthenticationLoginModule.class ) );
        Assertions.assertFalse( tried.contains( com.wikantik.auth.login.WebContainerLoginModule.class ) );
    }
}
