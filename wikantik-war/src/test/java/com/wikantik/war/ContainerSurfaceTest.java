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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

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

    @Test
    void theInventoryHoldsTheWholeSurface() throws Exception {
        final ContainerSurface surface = ContainerSurface.read( ContainerSurface.INVENTORY );
        assertEquals( 6, surface.listeners().size(), "listeners" );
        assertEquals( 29, surface.filters().size(), "filters" );
        assertEquals( "CsrfProtectionFilter", surface.filters().get( surface.filters().size() - 1 ).name(), "last filter of the chain" );
        assertEquals( 85, surface.servlets().size(), "servlets" );
        assertEquals( 99, surface.servlets().stream().mapToInt( s -> s.patterns().size() ).sum(), "servlet url-patterns" );
        assertEquals( 6, surface.errorPages().size(), "error pages" );
    }
}
