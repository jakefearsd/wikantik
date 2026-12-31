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
package com.wikantik.attestation;

import com.wikantik.WikiEngine;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.pagegraph.spine.PageBodyTracker;
import com.wikantik.pages.DefaultPageManager;
import com.wikantik.providers.CachingProvider;
import com.wikantik.util.TextUtil;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.sql.DataSource;
import java.util.Properties;

/** Wiring of the attestation services. */
public final class AttestationWiring {

    /** The switch for the whole feature (DPA-07); off by default. */
    public static final String PROP_ENABLED = "wikantik.attestation.enabled";

    /** The starts a {@code source.url} may have (DPA-14); blank accepts no link. */
    public static final String PROP_SOURCE_URL_PREFIXES = "wikantik.attestation.sourceUrlPrefixes";

    private static final Logger LOG = LogManager.getLogger( AttestationWiring.class );

    private AttestationWiring() {
    }

    /**
     * The one decision whether the feature is on: the setting (DPA-07), and a page store that keeps history
     * (DPA-26). Everything of the feature asks here.
     */
    public static boolean isOn( final Properties props, final PageManager pageManager ) {
        return TextUtil.getBooleanProperty( props, PROP_ENABLED, false ) && pageManager.getProvider().keepsHistory();
    }

    /**
     * Wires the feature at start, when it is on: the protection of attested pages against deletes, and the service
     * that keeps {@code page_body_state} current, for the structural index to tell, and the
     * {@link AttestationStore} the HTTP calls read. A standby writes nothing
     * ({@code Ha::mayWrite}). Switched on over a page store that keeps no history, it logs why it stays off.
     *
     * @return the service, or {@code null} while the feature is off: then nothing of it is built or run
     */
    public static PageBodyTracker bodyTracker( final WikiEngine engine, final Properties props,
                                               final DataSource dataSource, final PageManager pageManager ) {
        if ( !isOn( props, pageManager ) ) {
            if ( TextUtil.getBooleanProperty( props, PROP_ENABLED, false ) ) {
                // LOG.error justified: an operator switched the feature on and it cannot run on this page store (DPA-26)
                LOG.error( "{} is true, but the page provider ({}) keeps no page history, so attestations stay off",
                        PROP_ENABLED, storeName( pageManager.getProvider() ) );
            }
            return null;
        }
        protectAttestedPages( dataSource, pageManager );
        final PageBodyStateRepository rows = new PageBodyStateRepository( dataSource );
        engine.setManager( AttestationStore.class,
                new AttestationStore( rows, new PageAttestationRepository( dataSource ) ) );
        final PageBodyStateService service = new PageBodyStateService( rows,
                slug -> exists( pageManager, slug ), com.wikantik.ha.Ha::mayWrite );
        engine.setManager( PageBodyStateService.class, service );
        LOG.info( "Page body state is kept current" );
        return service;
    }

    /** The class that stores the pages, not the cache in front of it. */
    private static String storeName( final PageProvider provider ) {
        return ( provider instanceof CachingProvider cache ? cache.getRealProvider() : provider ).getClass().getName();
    }

    private static void protectAttestedPages( final DataSource dataSource, final PageManager pageManager ) {
        if ( !( pageManager instanceof DefaultPageManager manager ) ) {
            throw new IllegalStateException( "attestations need the default page manager to protect attested pages" );
        }
        manager.guardDeletesWith( new AttestedPageProtection(
                new PageAttestationRepository( dataSource ), new PageBodyStateRepository( dataSource ),
                pageManager.getProvider() ) );
    }

    /** A lookup that fails counts as "exists": a row is marked deleted only when its page is known to be gone. */
    private static boolean exists( final PageManager pageManager, final String slug ) {
        try {
            return pageManager.pageExists( slug );
        } catch ( final ProviderException e ) {
            LOG.warn( "Could not check whether page {} exists, so its body state row stays: {}", slug, e.getMessage(), e );
            return true;
        }
    }
}
