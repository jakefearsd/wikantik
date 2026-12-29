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
package com.wikantik.auth;

import com.wikantik.WikiSession;
import com.wikantik.api.core.Page;
import com.wikantik.api.core.Session;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Properties;

/**
 * Holds {@link DefaultAuthorizationManager}'s single {@link PrivateClusterGate} and answers the two questions the
 * manager asks of it: is this page (or page text) in a private cluster, and does this session hold a viewer group.
 *
 * <p>Why it exists: the gate is built lazily, on first use, from the settings read at initialization, because the
 * page manager it needs is not ready when the authorization manager initializes; that lifecycle is separate from the
 * decision logic. The invariant: no work at all while no private cluster is configured (no settings, or a disabled
 * gate), and administrators are never this class's concern: callers let AllPermission and the bootstrap
 * administrator through before asking. Viewer-group membership is checked through the calling manager's
 * {@link AuthorizationManager#hasRoleOrPrincipal}, so an override of that method still applies.</p>
 */
final class PrivateClusterAccess {

    private static final Logger LOG = LogManager.getLogger( DefaultAuthorizationManager.class );

    private final ManagerLookup managers;

    /** The wiki properties the gate is built from on first use (null: never initialized, gate off). */
    private Properties settings;

    /** The private-cluster rule; built lazily because the page manager is not ready when the manager initializes. */
    private volatile PrivateClusterGate gate;

    PrivateClusterAccess( final ManagerLookup managers ) {
        this.managers = managers;
    }

    /** Records the settings to build the gate from and drops any gate built before. */
    void configure( final Properties properties ) {
        settings = properties;
        gate = null;
    }

    /** Installs the gate directly (tests using the injecting constructor). */
    void setGate( final PrivateClusterGate gate ) {
        this.gate = gate;
    }

    /** The gate, built on first use from the settings read at initialization; null when never set. */
    PrivateClusterGate gate() {
        PrivateClusterGate current = gate;
        if ( current == null && settings != null ) {
            current = PrivateClusterGate.fromProperties( settings, managers.pageManager() );
            gate = current;
            if ( current.enabled() ) {
                LOG.info( "Private clusters {} are hidden from all but administrators, groups {} and mcp_agent keys",
                        current.privateClusters(), current.viewerGroups() );
            }
        }
        return current;
    }

    /**
     * True when {@code page} is in a private cluster and the session holds none of the viewer groups. A coding agent's
     * session ({@link WikiSession#isAgentReader()}) is let in to view, and only to view.
     *
     * @param viewOnly the permission being decided is {@code view} and nothing more
     */
    boolean hides( final AuthorizationManager owner, final Session session, final Page page, final boolean viewOnly ) {
        if( page == null || viewOnly && session instanceof WikiSession wikiSession && wikiSession.isAgentReader() ) {
            return false;
        }
        final PrivateClusterGate current = gate();
        if( current == null || !current.enabled() || !current.isPrivate( page ) ) {
            return false;
        }
        return !holdsViewerGroup( owner, session, current );
    }

    /** True when any private cluster is configured; while false, no page needs to be looked up to ask {@link #hides}. */
    boolean configured() {
        final PrivateClusterGate current = gate();
        return current != null && current.enabled();
    }

    /** True when the page text declares membership of a private cluster. */
    boolean isPrivateText( final String pageText ) {
        final PrivateClusterGate current = gate();
        return current != null && current.enabled() && current.isPrivateText( pageText );
    }

    /** True when {@code session} holds any of the gate's viewer groups. */
    boolean holdsViewerGroup( final AuthorizationManager owner, final Session session, final PrivateClusterGate current ) {
        for( final String group : current.viewerGroups() ) {
            if( owner.hasRoleOrPrincipal( session, new GroupPrincipal( group ) ) ) {
                return true;
            }
        }
        return false;
    }
}
