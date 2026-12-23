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
package com.wikantik.war;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** What the WAR carries. Runs once the WAR is built (the {@code packaged-libraries} execution in this module's pom). */
class PackagedLibrariesTest {

    private static List< Path > jars;

    @BeforeAll
    static void list() throws IOException {
        try ( Stream< Path > found = Files.list( Path.of( "target", "Wikantik", "WEB-INF", "lib" ) ) ) {
            jars = found.sorted().toList();
        }
    }

    private static List< String > named( final String pattern ) {
        return jars.stream().map( j -> j.getFileName().toString() ).filter( n -> n.matches( pattern ) ).toList();
    }

    /** Embedded Tomcat has its own copy of the servlet and logging classes; a second servlet API breaks the start. */
    @Test
    void nothingEmbeddedTomcatBringsIsPackagedTwice() {
        assertEquals( List.of(), named( "(jakarta\\.servlet-api|javax\\.servlet|tomcat-(servlet|catalina|coyote|juli)).*" ) );
    }

    /** The file itself also starts with {@code java -jar}, and holds the same libraries as the unpacked WAR. */
    @Test
    void theWarFileIsExecutable() throws IOException {
        try ( JarFile war = new JarFile( Path.of( "target", "Wikantik.war" ).toFile() ) ) {
            assertEquals( "com.wikantik.boot.WikantikApplication", war.getManifest().getMainAttributes().getValue( "Start-Class" ) );
            assertEquals( named( "(?!spring-boot-starter-).*" ), // a starter jar is empty, and left out
                    war.stream().map( JarEntry::getName ).filter( n -> n.startsWith( "WEB-INF/lib" ) && n.endsWith( ".jar" ) )
                            .map( n -> n.substring( n.lastIndexOf( '/' ) + 1 ) ).sorted().toList() );
        }
    }

    @Test
    void theContainerAndTheDatabasePoolAreOneTomcatVersion() {
        final String version = System.getProperty( "tomcat.version" );
        assertEquals( List.of( "tomcat-dbcp-" + version + ".jar", "tomcat-embed-core-" + version + ".jar" ),
                named( "tomcat-(dbcp|embed-core).*" ) );
    }

    /** An older pin on one Spring artifact would mix versions. */
    @Test
    void springIsOneVersion() {
        final List< String > versions = named( "spring-(aop|beans|context|core|expression|web)-.*" ).stream()
                .map( n -> n.replaceAll( "^spring-[a-z]+-|\\.jar$", "" ) ).distinct().toList();
        assertEquals( 1, versions.size(), versions.toString() );
    }

    /** Sign-in depends on it. SAML is left out: its libraries are for those who add them (SingleSignOn.md). */
    @Test
    void springSecurityIsOneVersionWithoutSaml() {
        final List< String > found = named( "spring-security-.*" );
        assertEquals( List.of( "core", "crypto", "oauth2-client", "oauth2-core", "oauth2-jose", "web" ),
                found.stream().map( n -> n.replaceAll( "^spring-security-|-[0-9.]+\\.jar$", "" ) ).toList() );
        assertEquals( 1, found.stream().map( n -> n.replaceAll( "^.*-|\\.jar$", "" ) ).distinct().count(), found.toString() );
        assertEquals( List.of(), named( "(opensaml|pac4j)-.*" ) );
    }

    /** Spring Boot's own version list would take both families back. */
    @Test
    void bothJacksonFamiliesKeepOurVersions() {
        assertEquals( List.of( "jackson-core-" + System.getProperty( "jackson2.version" ) + ".jar",
                "jackson-core-" + System.getProperty( "jackson3.version" ) + ".jar" ), named( "jackson-core-.*" ) );
        // Of the older family only the core is needed, by Tika.
        assertEquals( List.of( "jackson-databind-" + System.getProperty( "jackson3.version" ) + ".jar" ), named( "jackson-databind-.*" ) );
    }

    @Test
    void oneLoggingImplementationIsPackaged() throws IOException {
        int providers = 0;
        for ( final Path jar : jars ) {
            try ( JarFile file = new JarFile( jar.toFile() ) ) {
                providers += file.getEntry( "META-INF/services/org.slf4j.spi.SLF4JServiceProvider" ) == null ? 0 : 1;
            }
        }
        assertEquals( 1, providers );
        assertEquals( List.of(), named( "(logback|log4j-to-slf4j).*" ) );
    }
}
