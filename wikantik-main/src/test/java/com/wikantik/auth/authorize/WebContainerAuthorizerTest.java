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
package com.wikantik.auth.authorize;
import com.wikantik.InternalWikiException;
import com.wikantik.api.core.Engine;
import jakarta.servlet.ServletContext;
import org.apache.commons.lang3.ArrayUtils;
import com.wikantik.TestEngine;
import com.wikantik.WikiEngine;
import org.jdom2.Document;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.util.Properties;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class WebContainerAuthorizerTest
{
    WikiEngine m_engine;
    WebContainerAuthorizer m_authorizer;
    Document   m_webxml;

    @BeforeEach
    public void setUp() throws Exception
    {
        final Properties props = TestEngine.getTestProperties();
        m_engine = new TestEngine( props );
        m_authorizer = new WebContainerAuthorizer();
        m_authorizer.initialize( m_engine, props );
        m_webxml = m_authorizer.getWebXml();
        if ( m_webxml == null )
        {
            throw new Exception("Could not load web.xml");
        }
    }

    @Test
    public void testConstraints() throws Exception
    {
        Assertions.assertTrue( m_authorizer.isConstrained( "/delete", new Role( "Admin" ) ) );
        Assertions.assertTrue( m_authorizer.isConstrained( "/login", Role.AUTHENTICATED ) );
        Assertions.assertFalse( m_authorizer.isConstrained( "/preferences", Role.AUTHENTICATED ) );
    }

    @Test
    public void testGetRoles()
    {
        // We should find 2 roles: AUTHENTICATED plus custom role "Admin"
        final Principal[] roles = m_authorizer.getRoles();
        Assertions.assertEquals( 2, roles.length );
        Assertions.assertTrue( ArrayUtils.contains( roles, Role.AUTHENTICATED ) );
        Assertions.assertTrue( ArrayUtils.contains( roles, new Role( "Admin" ) ) );
    }

    @Test
    public void testRoles() throws Exception
    {
        final Role[] roles = m_authorizer.getRoles( m_webxml );
        boolean found = false;
        for ( int i = 0; i < roles.length; i++ )
        {
            if ( roles[i].equals( Role.AUTHENTICATED ) )
            {
                found = true;
            }
        }
        Assertions.assertTrue( found, "Didn't find AUTHENTICATED" );
        for ( int i = 0; i < roles.length; i++ )
        {
            if ( roles[i].equals( new Role( "Admin" ) ) )
            {
                found = true;
            }
        }
        Assertions.assertTrue( found, "Didn't find ADMIN" );
    }

    @Test
    public void testIsContainerAuthorized()
    {
        Assertions.assertTrue( m_authorizer.isContainerAuthorized() );
    }

    @Test
    void withoutADescriptorTheContainerManagesNothing() throws Exception
    {
        final Engine engine = mock( Engine.class );
        when( engine.getServletContext() ).thenReturn( mock( ServletContext.class ) ); // getResource answers null

        final WebContainerAuthorizer authorizer = new WebContainerAuthorizer();
        authorizer.initialize( engine, new Properties() );

        Assertions.assertFalse( authorizer.isContainerAuthorized() );
        Assertions.assertEquals( 0, authorizer.getRoles().length );
        Assertions.assertNull( authorizer.findRole( "Admin" ) );
        Assertions.assertFalse( authorizer.isConstrained( "/delete", Role.ALL ) );
    }

    @Test
    void aMalformedDescriptorStillStopsTheEngine() throws Exception
    {
        final Path broken = Files.writeString( Files.createTempFile( "web", ".xml" ), "<web-app><unclosed></web-app>" );
        try
        {
            final ServletContext context = mock( ServletContext.class );
            when( context.getResource( "/WEB-INF/web.xml" ) ).thenReturn( broken.toUri().toURL() );
            final Engine engine = mock( Engine.class );
            when( engine.getServletContext() ).thenReturn( context );
            Assertions.assertThrows( InternalWikiException.class,
                    () -> new WebContainerAuthorizer().initialize( engine, new Properties() ) );
        }
        finally
        {
            Files.delete( broken );
        }
    }
}
