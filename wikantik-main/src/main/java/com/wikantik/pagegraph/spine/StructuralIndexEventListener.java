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
package com.wikantik.pagegraph.spine;

import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.managers.PageManager;
import com.wikantik.content.PageRenamer;
import com.wikantik.event.PageLifecycleListener;
import com.wikantik.filters.FilterManager;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Forwards wiki {@link WikiPageEvent}s to the {@link DefaultStructuralIndexService}.
 * Wired from the {@code WikiEngine} bootstrap.
 *
 * <p>The save-side events fired in production come from
 * {@code DefaultFilterManager.fireEvent(...)} during {@code doPostSaveFiltering},
 * with the {@link FilterManager} as the event source — not the
 * {@link PageManager}. {@code PAGE_DELETED} is fired from {@link PageManager}.
 * The listener therefore registers on both sources and routes
 * {@code POST_SAVE_END} to {@code onPageSaved}, and {@code PAGE_DELETED} to
 * {@code onPageDeleted}. The bare {@code POST_SAVE} is deliberately ignored: a
 * {@code PageEventFilter} fires it as well, so handling both would run the sync twice per save.</p>
 */
public class StructuralIndexEventListener extends PageLifecycleListener {

    private static final Logger LOG = LogManager.getLogger( StructuralIndexEventListener.class );

    private final DefaultStructuralIndexService service;
    private final Runnable afterChange;
    private volatile PageManager store;
    private final java.util.List< Runnable > extraAfterChange = new java.util.concurrent.CopyOnWriteArrayList<>();

    public StructuralIndexEventListener( final DefaultStructuralIndexService service ) {
        this( service, () -> { } );
    }

    /**
     * @param afterChange run after the index has taken in each save, delete or rename (even when that failed), so a
     *                    cache built from the index (the Page Graph snapshot) is dropped only once the index is current
     */
    public StructuralIndexEventListener( final DefaultStructuralIndexService service, final Runnable afterChange ) {
        this.service = service;
        this.afterChange = afterChange;
    }

    /**
     * Adds an action run after the constructor's hook, once the index has taken in each save, delete or rename, for a
     * later-wired cache built from the index (Featured pages). A failing action is logged and never stops the rest.
     */
    public void addAfterChange( final Runnable action ) {
        extraAfterChange.add( action );
    }

    private void runAfterChange() {
        try {
            afterChange.run();
        } finally {
            for ( final Runnable extra : extraAfterChange ) {
                try {
                    extra.run();
                } catch ( final RuntimeException e ) {
                    LOG.warn( "structural index after-change action failed: {}", e.getMessage(), e );
                }
            }
        }
    }

    public void register( final PageManager pageManager, final FilterManager filterManager ) {
        listenTo( pageManager, filterManager );
        LOG.info( "Structural index event listener registered for PageManager + FilterManager events" );
    }

    /**
     * As {@link #register(PageManager, FilterManager)}, plus the renamer: {@code DefaultPageRenamer}
     * fires its {@link WikiPageRenameEvent} keyed on itself, never on the PageManager, so without
     * this the index keeps the canonical_id pointed at the old slug until the page is next saved.
     */
    public void register( final PageManager pageManager, final FilterManager filterManager,
                          final PageRenamer pageRenamer ) {
        register( pageManager, filterManager );
        if ( pageRenamer != null ) {
            listenTo( pageRenamer );
            LOG.info( "Structural index event listener registered for PageRenamer events" );
        }
    }

    @Override
    protected void onSaved( final String page ) {
        try {
            service.onPageSaved( page );
        } finally {
            runAfterChange();
        }
    }

    /**
     * Follows changes of page text that no save or delete event tells of (the page file on disk, a direct write, a
     * removed version): a page that is there is re-indexed as a save of it would be, one that is gone is dropped from
     * the index, and nothing is retired. Set only while page bodies are recorded; without it such a change leaves the
     * index alone.
     */
    public void followStoreChanges( final PageManager pages ) {
        this.store = pages;
    }

    @Override
    protected void onStoreChanged( final String page ) {
        final PageManager pages = store;
        if ( pages == null ) {
            return;
        }
        try {
            if ( mayExist( pages, page ) ) {
                service.refreshPage( page );
            } else {
                service.dropPage( page );
            }
        } finally {
            runAfterChange();
        }
    }

    /** A lookup that fails counts as "exists". */
    private static boolean mayExist( final PageManager pages, final String page ) {
        try {
            return pages.pageExists( page );
        } catch ( final ProviderException e ) {
            LOG.warn( "Could not check whether page {} exists; re-reading it: {}", page, e.getMessage(), e );
            return true;
        }
    }

    @Override
    protected void onDeleted( final String page ) {
        try {
            service.onPageDeleted( page );
        } finally {
            runAfterChange();
        }
    }

    @Override
    protected void onRenamed( final String from, final String to ) {
        try {
            service.onPageRenamed( from, to );
        } finally {
            runAfterChange();
        }
    }

    @Override
    protected String label() {
        return "structural index";
    }
}
