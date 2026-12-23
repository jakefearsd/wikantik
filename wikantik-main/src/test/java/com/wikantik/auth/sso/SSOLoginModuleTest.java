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

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.auth.WikiPrincipal;
import com.wikantik.auth.login.WebContainerCallbackHandler;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import javax.security.auth.Subject;
import javax.security.auth.callback.CallbackHandler;
import javax.security.auth.login.LoginException;
import javax.security.auth.spi.LoginModule;
import java.security.Principal;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

class SSOLoginModuleTest {

    private Subject subject;
    private TestEngine engine;

    @BeforeEach
    void setUp() throws Exception {
        engine = new TestEngine( TestEngine.getTestProperties() );
        subject = new Subject();
    }

    @Test
    void testLoginWithValidProfile() throws LoginException {
        // Create an assertion and put it in the session
        final AssertionBuilder profile = AssertionBuilder.saml();
        profile.setId( "jdoe" );
        profile.addAttribute( "preferred_username", "jdoe" );
        profile.addAttribute( "name", "John Doe" );
        profile.addAttribute( "email", "jdoe@example.com" );

        final HttpServletRequest request = createRequestWithSSOProfile( profile );
        final CallbackHandler handler = new WebContainerCallbackHandler( engine, request );

        final LoginModule module = new SSOLoginModule();
        module.initialize( subject, handler, new HashMap<>(), new HashMap<>() );

        Assertions.assertTrue( module.login() );
        Assertions.assertTrue( module.commit() );

        final Set< Principal > principals = subject.getPrincipals();
        Assertions.assertFalse( principals.isEmpty() );
        Assertions.assertTrue( principals.contains( new WikiPrincipal( "jdoe", WikiPrincipal.LOGIN_NAME ) ) );
    }

    @Test
    void testLoginWithNoProfile() throws LoginException {
        // Create a request with no assertion in session
        final HttpServletRequest request = HttpMockFactory.createHttpRequest();

        final CallbackHandler handler = new WebContainerCallbackHandler( engine, request );

        final LoginModule module = new SSOLoginModule();
        module.initialize( subject, handler, new HashMap<>(), new HashMap<>() );

        // login() should throw FailedLoginException (caught by JAAS, returns false)
        Assertions.assertThrows( LoginException.class, module::login );
    }

    @Test
    void testLoginWithSomethingElseInTheSession() throws LoginException {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest();
        final HttpSession session = request.getSession();
        Mockito.doReturn( new HashMap<>() ).when( session ).getAttribute( SsoAssertion.SESSION_ATTRIBUTE );

        final CallbackHandler handler = new WebContainerCallbackHandler( engine, request );

        final LoginModule module = new SSOLoginModule();
        module.initialize( subject, handler, new HashMap<>(), new HashMap<>() );

        Assertions.assertThrows( LoginException.class, module::login );
    }

    @Test
    void testLoginWithCustomClaimMapping() throws LoginException {
        final AssertionBuilder profile = AssertionBuilder.saml();
        profile.setId( "jdoe-id" );
        profile.addAttribute( "upn", "jdoe@corp.example.com" );

        final HttpServletRequest request = createRequestWithSSOProfile( profile );
        final CallbackHandler handler = new WebContainerCallbackHandler( engine, request );

        // Configure custom claim mapping via LoginModule options
        final Map< String, String > options = new HashMap<>();
        options.put( SSOLoginModule.OPTION_CLAIM_LOGIN_NAME, "upn" );

        final LoginModule module = new SSOLoginModule();
        module.initialize( subject, handler, new HashMap<>(), options );

        Assertions.assertTrue( module.login() );
        Assertions.assertTrue( module.commit() );

        final Set< Principal > principals = subject.getPrincipals();
        Assertions.assertTrue( principals.contains( new WikiPrincipal( "jdoe@corp.example.com", WikiPrincipal.LOGIN_NAME ) ) );
    }

    @Test
    void testLoginFallsBackToUsername() throws LoginException {
        // Profile with no preferred_username claim, but with a username set
        final AssertionBuilder profile = AssertionBuilder.saml();
        profile.setId( "jdoe-id" );

        final HttpServletRequest request = createRequestWithSSOProfile( profile );
        final CallbackHandler handler = new WebContainerCallbackHandler( engine, request );

        final LoginModule module = new SSOLoginModule();
        module.initialize( subject, handler, new HashMap<>(), new HashMap<>() );

        Assertions.assertTrue( module.login() );
        Assertions.assertTrue( module.commit() );

        // Should fall back to profile ID since there's no preferred_username or username
        final Set< Principal > principals = subject.getPrincipals();
        Assertions.assertFalse( principals.isEmpty() );
    }

    @Test
    void testLogout() throws LoginException {
        final AssertionBuilder profile = AssertionBuilder.saml();
        profile.setId( "jdoe" );
        profile.addAttribute( "preferred_username", "jdoe" );

        final HttpServletRequest request = createRequestWithSSOProfile( profile );
        final CallbackHandler handler = new WebContainerCallbackHandler( engine, request );

        final LoginModule module = new SSOLoginModule();
        module.initialize( subject, handler, new HashMap<>(), new HashMap<>() );

        module.login();
        module.commit();
        Assertions.assertFalse( subject.getPrincipals().isEmpty() );

        module.logout();
        Assertions.assertTrue( subject.getPrincipals().isEmpty() );
    }

    @Test
    void testExtractAssertionFromTheSession() {
        final SSOLoginModule module = new SSOLoginModule();
        final HttpSession session = HttpMockFactory.createHttpSession();

        final AssertionBuilder profile = AssertionBuilder.saml();
        profile.setId( "test-user" );
        profile.addAttribute( "preferred_username", "testuser" );

        profile.storeIn( session );

        final SsoAssertion extracted = SsoAssertion.in( session ).orElse( null );
        Assertions.assertNotNull( extracted );
        Assertions.assertEquals( "test-user", extracted.id() );
    }

    @Test
    void testExtractAssertionReturnsNothingForNoAssertion() {
        final SSOLoginModule module = new SSOLoginModule();
        final HttpSession session = HttpMockFactory.createHttpSession();

        // No assertion attribute set
        Mockito.doReturn( null ).when( session ).getAttribute( SsoAssertion.SESSION_ATTRIBUTE );

        Assertions.assertNull( SsoAssertion.in( session ).orElse( null ) );
    }

    @Test
    void testResolveLoginNameFromConfiguredClaim() {
        final SSOLoginModule module = new SSOLoginModule();
        // Initialize with options containing the custom claim
        module.initialize( new Subject(), Mockito.mock( CallbackHandler.class ), new HashMap<>(),
                Map.of( SSOLoginModule.OPTION_CLAIM_LOGIN_NAME, "email" ) );

        final AssertionBuilder profile = AssertionBuilder.saml();
        profile.addAttribute( "email", "user@example.com" );
        profile.addAttribute( "preferred_username", "someuser" );

        Assertions.assertEquals( "user@example.com", module.resolveLoginName( profile.build() ) );
    }

    @Test
    void testResolveLoginNameFallbackToUsername() {
        final SSOLoginModule module = new SSOLoginModule();
        module.initialize( new Subject(), Mockito.mock( CallbackHandler.class ), new HashMap<>(), new HashMap<>() );

        final AssertionBuilder profile = AssertionBuilder.saml();
        profile.setId( "profile-id" );
        // No preferred_username attribute and no username, so the id has to do

        final String loginName = module.resolveLoginName( profile.build() );
        Assertions.assertNotNull( loginName );
        Assertions.assertFalse( loginName.isBlank() );
    }

    /**
     * Helper to create a mock request with an assertion stored in the session.
     */
    private HttpServletRequest createRequestWithSSOProfile( final AssertionBuilder profile ) {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest();
        final HttpSession session = request.getSession();

        profile.storeIn( session );

        return request;
    }
}
