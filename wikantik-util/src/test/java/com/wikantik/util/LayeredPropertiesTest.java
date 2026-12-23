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
package com.wikantik.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LayeredPropertiesTest {

    private static final String NAME = "layered-test.properties";

    @TempDir
    Path dir;

    private URL folder( final String name, final String text ) throws IOException {
        final Path folder = Files.createDirectories( dir.resolve( name ) );
        if ( text != null ) {
            Files.writeString( folder.resolve( NAME ), text );
        }
        return folder.toUri().toURL();
    }

    /** One flat class path, the operator's folder first: how the Spring Boot application runs. */
    @Test
    void everyFileOnTheClassPathCounts() throws Exception {
        final URL operator = folder( "conf", "both = operator\nonly.operator = yes\n" );
        final URL bundled = folder( "app", "both = bundled\nonly.bundled = yes\n" );
        try ( URLClassLoader flat = new URLClassLoader( new URL[] { operator, bundled }, null ) ) {
            final Properties p = LayeredProperties.load( NAME, flat );
            assertEquals( "operator", p.getProperty( "both" ) );
            assertEquals( "yes", p.getProperty( "only.operator" ) );
            assertEquals( "yes", p.getProperty( "only.bundled" ), "the bundled defaults must not vanish" );
        }
    }

    /** The application's loader below the container's, as in a standalone Tomcat: the container's file wins. */
    @Test
    void theContainersLoaderStillWins() throws Exception {
        try ( URLClassLoader container = new URLClassLoader( new URL[] { folder( "lib", "both = operator\n" ) }, null );
              URLClassLoader application = new URLClassLoader( new URL[] { folder( "app", "both = bundled\nonly.bundled = yes\n" ) }, container ) ) {
            final Properties p = LayeredProperties.load( NAME, application, container );
            assertEquals( "operator", p.getProperty( "both" ) );
            assertEquals( "yes", p.getProperty( "only.bundled" ) );
        }
    }

    /** The thread's context loader is usually the application's own: naming it again must not undo the operator's file. */
    @Test
    void aLoaderNamedTwiceKeepsItsFirstPlace() throws Exception {
        try ( URLClassLoader container = new URLClassLoader( new URL[] { folder( "lib", "both = operator\n" ) }, null );
              ChildFirst application = new ChildFirst( folder( "app", "both = bundled\n" ), container ) ) {
            assertEquals( "operator", LayeredProperties.load( NAME, application, container, application ).getProperty( "both" ) );
        }
    }

    /** Finds its own files before its parent's, as Tomcat's application loader does. */
    private static final class ChildFirst extends URLClassLoader {
        ChildFirst( final URL own, final ClassLoader parent ) {
            super( new URL[] { own }, parent );
        }

        @Override
        public Enumeration< URL > getResources( final String name ) throws IOException {
            final List< URL > all = new ArrayList<>( Collections.list( findResources( name ) ) );
            all.addAll( Collections.list( getParent().getResources( name ) ) );
            return Collections.enumeration( all );
        }
    }

    @Test
    void noFileAndNoLoaderGiveNoSettings() throws Exception {
        try ( URLClassLoader empty = new URLClassLoader( new URL[] { folder( "empty", null ) }, null ) ) {
            assertTrue( LayeredProperties.load( NAME, empty, null ).isEmpty() );
        }
    }

    /** A malformed escape must not stop the start, nor hide the files that can be read. */
    @Test
    void anUnreadableFileIsSkipped() throws Exception {
        final URL broken = folder( "conf", "bad = \\u00zz\n" );
        final URL bundled = folder( "app", "only.bundled = yes\n" );
        try ( URLClassLoader flat = new URLClassLoader( new URL[] { broken, bundled }, null ) ) {
            assertEquals( "yes", LayeredProperties.load( NAME, flat ).getProperty( "only.bundled" ) );
        }
    }

    /** A loader that cannot even look, such as one whose jar has gone, must not hide what the others have. */
    @Test
    void aLoaderThatCannotLookIsSkipped() throws Exception {
        final ClassLoader failing = new ClassLoader( null ) {
            @Override
            public Enumeration< URL > getResources( final String name ) throws IOException {
                throw new IOException( "the jar has gone" );
            }
        };
        try ( URLClassLoader working = new URLClassLoader( new URL[] { folder( "app", "only.bundled = yes\n" ) }, null ) ) {
            assertEquals( "yes", LayeredProperties.load( NAME, working, failing ).getProperty( "only.bundled" ) );
        }
    }
}
