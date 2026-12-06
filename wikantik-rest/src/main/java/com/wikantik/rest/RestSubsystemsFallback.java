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
package com.wikantik.rest;

import com.wikantik.api.core.Engine;

/**
 * Builds a {@link com.wikantik.WikiSubsystems} bundle from an {@link Engine}'s legacy registry, for
 * {@link RestServletBase#getSubsystems()} when the servlet context carries no bundle (unit-test harnesses that
 * build the engine via {@code TestEngine.setManager(...)}). Fields the engine did not register come back
 * {@code null}, mirroring the legacy {@code getManager()} behavior. Removed with the legacy registry (Phase 9).
 */
final class RestSubsystemsFallback {

    private RestSubsystemsFallback() {
    }

    /** The sparse bundle for {@code engine}, or {@code null} when there is no engine. */
    static com.wikantik.WikiSubsystems fromEngine( final Engine engine ) {
        if ( engine == null ) {
            return null;
        }
        // Prefer the engine's own typed accessor when it has one (i.e. a
        // real WikiEngine that went through initialize() and the subsystem
        // services exist).
        final com.wikantik.core.subsystem.CoreSubsystem.Services coreServices =
            com.wikantik.core.subsystem.CoreSubsystemBridge.fromLegacyEngine( engine );
        final com.wikantik.auth.subsystem.AuthSubsystem.Services authServices =
            com.wikantik.auth.subsystem.AuthSubsystemBridge.fromLegacyEngine( engine );
        final com.wikantik.page.subsystem.PageSubsystem.Services pageServices =
            com.wikantik.page.subsystem.PageSubsystemBridge.fromLegacyEngine( engine );
        final com.wikantik.render.subsystem.RenderingSubsystem.Services renderingServices =
            com.wikantik.render.subsystem.RenderingSubsystemBridge.fromLegacyEngine( engine );
        final com.wikantik.search.subsystem.SearchSubsystem.Services searchServices =
            com.wikantik.search.subsystem.SearchSubsystemBridge.fromLegacyEngine( engine );
        com.wikantik.persistence.subsystem.PersistenceSubsystem.Services persistenceServices = null;
        if ( engine instanceof com.wikantik.WikiEngine wikiEngine ) {
            persistenceServices = wikiEngine.getPersistenceSubsystem();
            final com.wikantik.knowledge.subsystem.KnowledgeSubsystem.Services kgServices =
                wikiEngine.getKnowledgeSubsystem();
            final com.wikantik.pagegraph.subsystem.PageGraphSubsystem.Services pgServices =
                com.wikantik.pagegraph.subsystem.PageGraphSubsystemBridge.fromLegacyEngine( engine );
            if ( kgServices != null ) {
                return new com.wikantik.WikiSubsystems(
                    coreServices, persistenceServices, authServices, pageServices,
                    renderingServices, searchServices, kgServices, pgServices );
            }
        }
        final com.wikantik.pagegraph.subsystem.PageGraphSubsystem.Services pgServices =
            com.wikantik.pagegraph.subsystem.PageGraphSubsystemBridge.fromLegacyEngine( engine );
        return new com.wikantik.WikiSubsystems(
            coreServices,
            persistenceServices,
            authServices,
            pageServices,
            renderingServices,
            searchServices,
            com.wikantik.knowledge.subsystem.KnowledgeSubsystemBridge.fromLegacyEngine( engine ),
            pgServices );
    }
}
