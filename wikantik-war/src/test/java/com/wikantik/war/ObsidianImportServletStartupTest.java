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


import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Obsidian import servlet sweeps stale upload spools in {@code init()}; without {@code load-on-startup} that
 * only happens on the first import request after a restart, so a crash's leftovers could sit on disk indefinitely.
 */
class ObsidianImportServletStartupTest {

    @Test
    void importServletLoadsOnStartup() throws Exception {
        final ContainerSurface.Servlet servlet = ContainerSurface.read( ContainerSurface.INVENTORY ).servlet( "ObsidianImportResource" );
        assertNotNull( servlet, "ObsidianImportResource servlet missing from the surface inventory" );
        final Integer order = servlet.loadOnStartup();
        assertNotNull( order, "ObsidianImportResource needs <load-on-startup> so the stale-spool sweep runs at startup" );
        assertTrue( order > 0, "load-on-startup must be positive: " + order );
    }
}
