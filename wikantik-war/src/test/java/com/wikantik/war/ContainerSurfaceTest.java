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

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.wikantik.http.mvc.HttpController;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Compares what the application registers with Tomcat with {@code src/main/surface/container-surface.json}, so that a
 * servlet, a filter or its place in the chain cannot go missing unnoticed. After an intended change, edit the file too.
 */
class ContainerSurfaceTest {

    @Test
    void theContainerRunsWhatTheInventoryLists( @TempDir final Path base ) throws Exception {
        try ( BareContainer container = BareContainer.start( base ) ) {
            final List< String > differences = ContainerSurface.read( ContainerSurface.INVENTORY ).differences( container.surface() );
            assertTrue( differences.isEmpty(), ContainerSurface.INVENTORY + " and the container differ:\n  "
                    + String.join( "\n  ", differences ) );
        }
    }

    /** A controller that nobody registers would compile, pass its own tests and answer nothing. */
    @Test
    void everyControllerIsRegistered( @TempDir final Path base ) throws Exception {
        final Set< String > written = new ClassFileImporter()
                .withImportOption( new ImportOption.DoNotIncludeTests() ).importPackages( "com.wikantik" ).stream()
                .filter( c -> c.isAssignableTo( HttpController.class ) || c.isAnnotatedWith( RestController.class ) )
                .filter( c -> !c.getModifiers().contains( JavaModifier.ABSTRACT ) )
                .map( JavaClass::getName ).collect( Collectors.toCollection( TreeSet::new ) );
        assertTrue( written.size() > 70, "found only " + written );
        try ( BareContainer container = BareContainer.start( base ) ) {
            container.surface().servlets().forEach( s -> written.remove( s.className() ) );
        }
        assertEquals( Set.of(), written, "not in WikiControllers, or without @RestController" );
    }

    @Test
    void theInventoryHoldsTheWholeSurface() throws Exception {
        final ContainerSurface surface = ContainerSurface.read( ContainerSurface.INVENTORY );
        assertEquals( 6, surface.listeners().size(), "listeners" );
        assertEquals( 31, surface.filters().size(), "filters" );
        assertEquals( "CsrfProtectionFilter", surface.filters().get( surface.filters().size() - 1 ).name(), "last filter of the chain" );
        assertEquals( 88, surface.servlets().size(), "servlets" );
        assertEquals( 103, surface.servlets().stream().mapToInt( s -> s.patterns().size() ).sum(), "servlet url-patterns" );
        assertEquals( 6, surface.errorPages().size(), "error pages" );
    }
}
