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
package com.wikantik.preferences;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import com.wikantik.TestEngine;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.Page;
import com.wikantik.api.spi.Wiki;
import com.wikantik.api.managers.PageManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;


/**
 * Unit tests for Preferences class.
 */
class PreferencesTest {

    private TestEngine testEngine;
    private Context wikiContext;
    private Page testPage;

    @BeforeEach
    void setUp() throws Exception {
        testEngine = TestEngine.build();
        testEngine.saveText( "PreferencesTestPage", "Test content for preferences" );
        testPage = testEngine.getManager( PageManager.class ).getPage( "PreferencesTestPage" );
        wikiContext = Wiki.context().create( testEngine, testPage );
    }

    @AfterEach
    void tearDown() {
        testEngine.deleteTestPage( "PreferencesTestPage" );
        testEngine.stop();
    }

    @Test
    void testGetPreferenceReturnsNullWhenNoRequest() {
        final Context ctx = mock( Context.class );
        doReturn( null ).when( ctx ).getHttpRequest();

        final String result = Preferences.getPreference( ctx, "SkinName" );
        assertNull( result, "Should return null when no request available" );
    }

    @Test
    void testGetPreferenceReturnsNullWhenNoPreferencesInSession() {
        final HttpServletRequest mockRequest = mock( HttpServletRequest.class );
        final HttpSession mockSession = mock( HttpSession.class );
        doReturn( mockSession ).when( mockRequest ).getSession( false );
        doReturn( null ).when( mockSession ).getAttribute( Preferences.SESSIONPREFS );

        final Context ctx = mock( Context.class );
        doReturn( mockRequest ).when( ctx ).getHttpRequest();

        final String result = Preferences.getPreference( ctx, "SkinName" );
        assertNull( result, "Should return null when preferences not loaded" );
    }

    /** Rendering for a request without a session (anonymous, stateless Basic) must not create one to read prefs. */
    @Test
    void testGetPreferenceNeverCreatesASession() {
        final HttpServletRequest mockRequest = mock( HttpServletRequest.class );
        doReturn( null ).when( mockRequest ).getSession( false );
        final Context ctx = mock( Context.class );
        doReturn( mockRequest ).when( ctx ).getHttpRequest();

        assertNull( Preferences.getPreference( ctx, "SkinName" ) );
        org.mockito.Mockito.verify( mockRequest, org.mockito.Mockito.never() ).getSession();
        org.mockito.Mockito.verify( mockRequest, org.mockito.Mockito.never() ).getSession( true );
    }

    @Test
    void testGetPreferenceReturnsValueWhenPresent() {
        // Manually populate session with a Preferences object
        final Preferences prefs = new Preferences();
        prefs.put( "SkinName", "TestSkin" );

        final HttpSession mockSession = mock( HttpSession.class );
        doReturn( prefs ).when( mockSession ).getAttribute( Preferences.SESSIONPREFS );

        final HttpServletRequest mockRequest = mock( HttpServletRequest.class );
        doReturn( mockSession ).when( mockRequest ).getSession( false );

        final Context ctx = mock( Context.class );
        doReturn( mockRequest ).when( ctx ).getHttpRequest();

        assertEquals( "TestSkin", Preferences.getPreference( ctx, "SkinName" ) );
    }

    @Test
    void testGetLocaleReturnsDefaultWhenNoPreferences() {
        // getLocale should fall back to JVM default when no prefs/request are available
        final Locale locale = Preferences.getLocale( wikiContext );
        assertNotNull( locale, "getLocale should always return a non-null Locale" );
    }

    @Test
    void testGetLocaleTreatsBlankDefaultLocalePropertyAsUnset() {
        // ini/wikantik.properties declares "wikantik.preferences.default-locale =" (blank) as its
        // shipped default. With commons-lang3 3.20.0, LocaleUtils.toLocale("") returns a non-null
        // empty Locale rather than throwing, so a naive `loc == null` check never falls through to
        // the browser/JVM-default branch. Assert the blank property behaves like an absent one.
        testEngine.getWikiProperties().setProperty( "wikantik.preferences.default-locale", "" );

        final Locale locale = Preferences.getLocale( wikiContext );

        assertEquals( Locale.getDefault(), locale, "blank default-locale should fall through to the JVM default (no HTTP request in this context)" );
    }

}
