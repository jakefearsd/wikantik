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
package com.wikantik.featured;

import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Session;
import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.SystemPageRegistry;
import com.wikantik.api.pagegraph.PageDescriptor;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.permissions.PermissionFilter;
import com.wikantik.core.subsystem.CoreSubsystemBridge;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Optional;

/** {@link PageCatalog} over the live structural index and the engine's permission, system-page and draft rules. */
final class EnginePageCatalog implements PageCatalog {

    private static final Logger LOG = LogManager.getLogger( EnginePageCatalog.class );

    private final Engine engine;
    private final StructuralIndexService liveIndex;

    EnginePageCatalog( final Engine engine, final StructuralIndexService liveIndex ) {
        this.engine = engine;
        this.liveIndex = liveIndex;
    }

    @Override
    public Optional< FeaturedPage > resolve( final String canonicalId ) {
        return liveIndex.getByCanonicalId( canonicalId ).map( EnginePageCatalog::toFeatured );
    }

    private static FeaturedPage toFeatured( final PageDescriptor d ) {
        return new FeaturedPage( d.canonicalId(), d.slug(), d.title() == null ? d.slug() : d.title(),
                d.summary() == null ? "" : d.summary() );
    }

    @Override
    public Optional< String > canonicalIdOf( final String slug ) {
        return liveIndex.resolveCanonicalIdFromSlug( slug );
    }

    @Override
    public boolean eligible( final String slug ) {
        try {
            final SystemPageRegistry registry = CoreSubsystemBridge.fromLegacyEngine( engine ).systemPageRegistry();
            if ( registry != null && registry.isSystemPage( slug ) ) {
                return false;
            }
            final PageManager pm = com.wikantik.page.subsystem.PageSubsystemBridge.fromLegacyEngine( engine ).pages();
            if ( !pm.pageExists( slug ) ) {
                return false;
            }
            final Session guest = Wiki.session().guest( engine );
            if ( !new PermissionFilter( engine ).canAccessQuietly( guest, slug, "view" ) ) {
                return false;
            }
            return !isDraft( pm.getPureText( slug, com.wikantik.api.providers.PageProvider.LATEST_VERSION ) );
        } catch ( final RuntimeException | com.wikantik.api.exceptions.ProviderException e ) {
            LOG.warn( "Featured: eligibility check for '{}' failed, treating as not eligible: {}", slug, e.getMessage(), e );
            return false;
        }
    }

    private static boolean isDraft( final String text ) {
        final Object status = FrontmatterParser.parse( text == null ? "" : text ).metadata().get( "status" );
        return status != null && "draft".equalsIgnoreCase( status.toString().trim() );
    }
}
