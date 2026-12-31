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

import com.wikantik.api.core.Page;
import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.api.managers.PageManager;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * What {@link DefaultStructuralIndexService} tells its {@link PageBodyTracker}. With no tracker installed every call
 * does nothing: no page is read for it and nothing is parsed.
 */
final class BodyTracking {

    private static final Logger LOG = LogManager.getLogger( BodyTracking.class );

    /** Told of the pages of one rebuild: each one read ({@code text}) or unread (null), then finished. */
    interface Rebuild {
        void page( Page page, String canonicalId, String text );

        void finish();
    }

    private static final Rebuild NOBODY = new Rebuild() {
        @Override
        public void page( final Page page, final String canonicalId, final String text ) {
        }

        @Override
        public void finish() {
        }
    };

    private volatile PageBodyTracker tracker;

    void install( final PageBodyTracker newTracker ) {
        this.tracker = newTracker;
    }

    boolean active() {
        return tracker != null;
    }

    /**
     * A page was indexed from {@code indexed}. A blank one is read again: the index takes a page it could not read as
     * blank, and nothing is told of an unread page.
     */
    void read( final PageManager pageManager, final Page page, final String indexed ) {
        final PageBodyTracker t = tracker;
        if ( t == null ) {
            return;
        }
        final String text = indexed.isEmpty() ? PageTextReads.text( pageManager, page ) : indexed;
        if ( text != null ) {
            t.pageRead( page.getName(), authoredId( text ), page.getVersion(), text );
        }
    }

    /** Tells that a page is gone, unless the page store may still hold it. */
    void goneUnlessPresent( final CanonicalIdSharers sharers, final String pageName ) {
        final PageBodyTracker t = tracker;
        if ( t != null && !sharers.mayStillExist( pageName ) ) {
            t.pageGone( pageName );
        }
    }

    Rebuild rebuild() {
        final PageBodyTracker t = tracker;
        if ( t == null ) {
            return NOBODY;
        }
        final PageBodyTracker.Check check = t.startCheck();
        return new Rebuild() {
            @Override
            public void page( final Page page, final String canonicalId, final String text ) {
                if ( text == null ) {
                    check.pageUnread( page.getName() );
                } else {
                    check.pageRead( page.getName(), canonicalId, page.getVersion(), text );
                }
            }

            @Override
            public void finish() {
                check.finish();
            }
        };
    }

    /**
     * The check of a rebuild on its own, for the persist that reuses the projection: a container that was a standby
     * recorded nothing while it built it.
     */
    void checkAll( final PageManager pageManager ) {
        if ( tracker == null ) {
            return;
        }
        final Rebuild check = rebuild();
        try {
            for ( final Page p : pageManager.getAllPages() ) {
                final String text = PageTextReads.text( pageManager, p );
                check.page( p, text == null ? null : authoredId( text ), text );
            }
            check.finish();
        } catch ( final Exception e ) {
            LOG.warn( "Could not check the recorded page bodies; the next rebuild does: {}", e.getMessage(), e );
        }
    }

    private static String authoredId( final String text ) {
        return SpineFrontmatter.asString( FrontmatterParser.parse( text ).metadata().get( "canonical_id" ) );
    }
}
