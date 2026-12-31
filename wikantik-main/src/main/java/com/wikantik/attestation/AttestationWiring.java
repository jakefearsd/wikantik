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
import com.wikantik.pagegraph.spine.PageBodyTracker;
import com.wikantik.util.TextUtil;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.sql.DataSource;
import java.util.Properties;

/** Wiring of the attestation services. */
public final class AttestationWiring {

    /** The switch for the whole feature (DPA-07); off by default. */
    public static final String PROP_ENABLED = "wikantik.attestation.enabled";

    private static final Logger LOG = LogManager.getLogger( AttestationWiring.class );

    private AttestationWiring() {
    }

    /**
     * Builds and registers the service that keeps {@code page_body_state} current, for the structural index to tell.
     * A standby writes nothing ({@code Ha::mayWrite}).
     *
     * @return the service, or {@code null} while the feature is off: then nothing of it is built or run
     */
    public static PageBodyTracker bodyTracker( final WikiEngine engine, final Properties props,
                                               final DataSource dataSource, final PageManager pageManager ) {
        if ( !TextUtil.getBooleanProperty( props, PROP_ENABLED, false ) ) {
            return null;
        }
        final PageBodyStateService service = new PageBodyStateService(
                new PageBodyStateRepository( dataSource ),
                slug -> exists( pageManager, slug ), com.wikantik.ha.Ha::mayWrite );
        engine.setManager( PageBodyStateService.class, service );
        LOG.info( "Page body state is kept current" );
        return service;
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
