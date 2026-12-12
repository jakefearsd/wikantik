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

import com.wikantik.TestEngine;
import com.wikantik.api.core.Context;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.spi.Wiki;
import com.wikantik.content.PageRenamer;
import com.wikantik.filters.FilterManager;
import com.wikantik.event.WikiEventListener;
import com.wikantik.event.WikiEventManager;
import com.wikantik.event.WikiPageEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static com.wikantik.TestEngine.with;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** A save, delete or rename must drop the cached selection: observed through the store reloads a recompute causes. */
class FeaturedInvalidationListenerTest {

    private TestEngine engine;
    private final AtomicInteger loads = new AtomicInteger();
    private FeaturedSelection selection;
    @SuppressWarnings( "unused" ) private WikiEventListener listener; // weakly held by the event manager

    @BeforeEach
    void setUp() {
        engine = TestEngine.build( with( "wikantik.cache.enable", "false" ) );
        final FeaturedCurationStore store = new FeaturedCurationStore() {
            @Override public CurationConfig load() { loads.incrementAndGet(); return CurationConfig.defaults(); }
            @Override public void save( final CurationConfig c ) { }
        };
        final PageCatalog catalog = new PageCatalog() {
            @Override public Optional< FeaturedPage > resolve( final String id ) { return Optional.empty(); }
            @Override public boolean eligible( final String slug ) { return true; }
            @Override public Optional< String > canonicalIdOf( final String slug ) { return Optional.empty(); }
        };
        selection = new FeaturedSelection( store, catalog, Map.of( "curated_then_engagement", new CuratedSource() ), e -> { } );
        listener = FeaturedWiringHelper.registerInvalidation( selection, engine.getManager( PageManager.class ),
                engine.getManager( FilterManager.class ), engine.getManager( PageRenamer.class ) );
    }

    @AfterEach
    void tearDown() {
        for ( final String n : List.of( "InvP", "InvQ" ) ) {
            engine.deleteTestPage( n );
        }
        engine.stop();
    }

    /** Warms the cache, runs the action, then reports whether the next select recomputed. */
    private boolean invalidates( final ThrowingRunnable action ) throws Exception {
        selection.select( 5 );
        final int before = loads.get();
        selection.select( 5 );
        assertEquals( before, loads.get(), "second select must be served from cache" );
        action.run();
        selection.select( 5 );
        return loads.get() > before;
    }

    @Test
    void aSaveInvalidates() throws Exception {
        org.junit.jupiter.api.Assertions.assertTrue( invalidates( () -> engine.saveText( "InvP", "hello" ) ) );
    }

    @Test
    void aDeleteInvalidates() throws Exception {
        engine.saveText( "InvP", "hello" );
        org.junit.jupiter.api.Assertions.assertTrue( invalidates( () -> engine.getManager( PageManager.class ).deletePage( "InvP" ) ) );
    }

    @Test
    void aRenameInvalidates() throws Exception {
        engine.saveText( "InvP", "hello" );
        final PageManager pm = engine.getManager( PageManager.class );
        final Context ctx = Wiki.context().create( engine, pm.getPage( "InvP" ) );
        org.junit.jupiter.api.Assertions.assertTrue( invalidates(
                () -> engine.getManager( PageRenamer.class ).renamePage( ctx, "InvP", "InvQ", false ) ) );
    }

    /** The directory watcher fires only POST_SAVE_BEGIN for an out-of-API change; that must drop the cache too. */
    @Test
    void anExternalChangeSignalledAsPostSaveBeginInvalidates() throws Exception {
        org.junit.jupiter.api.Assertions.assertTrue( invalidates( () -> WikiEventManager.fireEvent(
                engine.getManager( FilterManager.class ),
                new WikiPageEvent( engine, WikiPageEvent.POST_SAVE_BEGIN, "InvP" ) ) ) );
    }

    @FunctionalInterface
    private interface ThrowingRunnable { void run() throws Exception; }
}
