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
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.managers.PageManager;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Reads a page's text for the structural index, telling a failed read apart from an empty page.
 * {@link PageManager#getPureText(Page)} turns a {@link ProviderException} into {@code ""}, so an empty text is read
 * again through {@link PageManager#getPageText(String, int)}, which throws on failure, and that second read's text is
 * the one used: {@code ""} is an empty page; any other text means the first read failed and the second got the page
 * as it is now, so the page is indexed from it and nothing is left unread. Only a second read that throws or finds
 * nothing counts as a failed read. The index uses this to know whether its projection holds every page as the store
 * does, which is what a promotion's vouch relies on.
 */
final class PageTextReads {

    private static final Logger LOG = LogManager.getLogger( PageTextReads.class );

    private PageTextReads() {
    }

    /**
     * @return the page's text, or null when it could not be read
     */
    static String text( final PageManager pageManager, final Page page ) {
        final String first = pageManager.getPureText( page );
        if ( first != null && !first.isEmpty() ) {
            return first;
        }
        try {
            return pageManager.getPageText( page.getName(), page.getVersion() );
        } catch ( final ProviderException | RuntimeException e ) {
            LOG.warn( "Page {} could not be read, so it is indexed without its text: {}", page.getName(),
                    e.getMessage() );
            return null;
        }
    }

    /**
     * The text to index the page from: as {@link #text}, an unread page indexed blank, unless {@code mustRead}.
     *
     * @return empty when {@code mustRead} and the page could not be read
     */
    static java.util.Optional< String > forIndex( final PageManager pageManager, final Page page,
                                                 final boolean mustRead ) {
        final String text = text( pageManager, page );
        return mustRead && text == null ? java.util.Optional.empty() : java.util.Optional.of( orEmpty( text ) );
    }

    /** @return 1 for a text {@link #text} could not read, else 0 (for a count) */
    static int failures( final String text ) {
        return text == null ? 1 : 0;
    }

    /** @return {@code text}, or {@code ""} for one that could not be read (indexed blank, as before) */
    static String orEmpty( final String text ) {
        return text == null ? "" : text;
    }
}
