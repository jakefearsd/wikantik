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
package com.wikantik;

import com.wikantik.api.core.ContextEnum;
import com.wikantik.api.core.Engine;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.AuthorizationManager;
import com.wikantik.auth.UserManager;
import com.wikantik.auth.authorize.GroupManager;
import com.wikantik.api.managers.PageManager;
import com.wikantik.ui.CommandResolver;
import com.wikantik.ui.GenericCommand;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Characterization of the {@link WikiContext} construction, template-selection and command-refresh
 * paths that {@link WikiContextCITest} leaves open; pins behavior ahead of the class decomposition.
 */
@ExtendWith( MockitoExtension.class )
@MockitoSettings( strictness = Strictness.LENIENT )
class WikiContextCharacterizationTest {

    @Mock private CommandResolver commandResolver;
    @Mock private PageManager pageManager;
    @Mock private AuthorizationManager authorizationManager;
    @Mock private UserManager userManager;
    @Mock private GroupManager groupManager;
    @Mock private AuthenticationManager authenticationManager;

    private Engine engine;
    private WikiPage frontPage;

    @BeforeEach
    void setUp() {
        engine = MockEngineBuilder.engine()
                .with( CommandResolver.class, commandResolver )
                .with( PageManager.class, pageManager )
                .with( AuthorizationManager.class, authorizationManager )
                .with( UserManager.class, userManager )
                .with( GroupManager.class, groupManager )
                .with( AuthenticationManager.class, authenticationManager )
                .build();
        when( engine.getFrontPage() ).thenReturn( "Main" );
        when( engine.getTemplateDir() ).thenReturn( "default" );
        frontPage = new WikiPage( engine, "Main" );
        when( pageManager.getPage( "Main" ) ).thenReturn( frontPage );
        when( commandResolver.findCommand( any(), any() ) )
                .thenAnswer( inv -> CommandResolver.findCommand( inv.getArgument( 1 ) ) );
    }

    private WikiContext viewContext( final HttpServletRequest request ) {
        return new WikiContext( engine, request, GenericCommand.PAGE_VIEW.targetedCommand( frontPage ), commandResolver );
    }

    @Test
    void emptyViewCommandIsRetargetedToFrontPage() {
        final WikiContext ctx = new WikiContext( engine, null, GenericCommand.PAGE_VIEW, commandResolver );
        assertSame( frontPage, ctx.getPage() );
        assertSame( frontPage, ctx.getRealPage() );
        assertSame( frontPage, ctx.getCommand().getTarget() );
        assertEquals( "Main", ctx.getName() );
    }

    @Test
    void nonViewPageCommandWithoutTargetStillDefaultsPageToFrontPage() {
        final WikiContext ctx = new WikiContext( engine, null, GenericCommand.PAGE_EDIT, commandResolver );
        assertSame( frontPage, ctx.getPage() );
        assertNull( ctx.getCommand().getTarget(), "only the empty VIEW command is retargeted" );
    }

    @Test
    void nonPageCommandStillGetsFrontPageAsPage() {
        final WikiContext ctx = new WikiContext( engine, null, GenericCommand.WIKI_FIND, commandResolver );
        assertSame( frontPage, ctx.getPage() );
        assertEquals( GenericCommand.WIKI_FIND.getName(), ctx.getName() );
    }

    @Test
    void skinParameterOverridesTemplateAndStripsPunctuation() {
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getParameter( "skin" ) ).thenReturn( "../my-skin!" );
        assertEquals( "myskin", viewContext( request ).getTemplate() );
    }

    @Test
    void pageTemplateAttributeUsedWhenNoSkinParameter() {
        frontPage.setAttribute( Engine.PROP_TEMPLATEDIR, "pagetpl" );
        assertEquals( "pagetpl", viewContext( mock( HttpServletRequest.class ) ).getTemplate() );
    }

    @Test
    void skinParameterWinsOverPageTemplateAttribute() {
        frontPage.setAttribute( Engine.PROP_TEMPLATEDIR, "pagetpl" );
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getParameter( "skin" ) ).thenReturn( "skinny" );
        assertEquals( "skinny", viewContext( request ).getTemplate() );
    }

    @Test
    void engineDefaultTemplateWhenNothingOverrides() {
        assertEquals( "default", viewContext( mock( HttpServletRequest.class ) ).getTemplate() );
    }

    @Test
    void setRequestContextNullFallsBackToPageNoneCommand() {
        final WikiContext ctx = viewContext( null );
        ctx.setRequestContext( null );
        assertEquals( ContextEnum.PAGE_NONE.getRequestContext(), ctx.getRequestContext() );
    }

    @Test
    void setPageRetargetsPageCommandAndNameFollows() {
        final WikiContext ctx = viewContext( null );
        final WikiPage other = new WikiPage( engine, "Other" );
        ctx.setPage( other );
        assertSame( other, ctx.getPage() );
        assertSame( other, ctx.getCommand().getTarget() );
        assertEquals( "Other", ctx.getName() );
    }

    @Test
    void setVariableRefreshesCommandFromResolver() {
        final WikiContext ctx = new WikiContext( engine, null,
                GenericCommand.PAGE_EDIT.targetedCommand( frontPage ), commandResolver );
        ctx.setVariable( "k", "v" );
        assertEquals( "v", ctx.<String>getVariable( "k" ) );
        assertEquals( ContextEnum.PAGE_EDIT.getRequestContext(), ctx.getRequestContext() );
        assertSame( frontPage, ctx.getCommand().getTarget() );
    }

    @Test
    void requestContextConstructorRejectsUnconfiguredEngine() {
        when( engine.isConfigured() ).thenReturn( false );
        assertThrows( InternalWikiException.class,
                () -> new WikiContext( engine, null, ContextEnum.PAGE_VIEW.getRequestContext() ) );
    }

    @Test
    void getNameWithoutPageReportsPlaceholder() {
        final WikiContext ctx = viewContext( null );
        ctx.setPage( null );
        assertEquals( "<no page>", ctx.getName() );
    }

    @Test
    void cloneAndDeepCloneCarryVariablesWithoutSharingMutations() {
        final WikiContext ctx = viewContext( null );
        ctx.setVariable( "a", "1" );
        final WikiContext shallow = ctx.clone();
        final WikiContext deep = ctx.deepClone();
        assertEquals( "1", shallow.<String>getVariable( "a" ) );
        assertEquals( "1", deep.<String>getVariable( "a" ) );
        deep.setVariable( "a", "2" );
        assertEquals( "1", ctx.<String>getVariable( "a" ) );
    }
}
