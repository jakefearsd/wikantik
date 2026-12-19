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
 * Tells a page that is empty from one whose read failed. {@link PageManager#getPureText(Page)} turns a
 * {@link ProviderException} into {@code ""}, so an empty text is checked again through the read that throws. The
 * structural index uses this to know whether its projection holds every page as the store does, which is what a
 * promotion's vouch relies on.
 */
final class PageTextReads {

    private static final Logger LOG = LogManager.getLogger( PageTextReads.class );

    private PageTextReads() {
    }

    /**
     * @param raw what {@code getPureText} returned for {@code page}
     * @return 1 when {@code raw} stands for a failed read rather than the page's text, else 0 (for a count)
     */
    static int failures( final PageManager pageManager, final Page page, final String raw ) {
        return readFailed( pageManager, page, raw ) ? 1 : 0;
    }

    /**
     * Reads the named page as {@link DefaultStructuralIndexService#refreshPage} will. Never throws.
     *
     * @return true when the page exists and its read failed (a missing page is for the caller to handle)
     */
    static boolean readFails( final PageManager pageManager, final String pageName ) {
        try {
            final Page page = pageManager.getPage( pageName );
            return page != null && readFailed( pageManager, page, pageManager.getPureText( page ) );
        } catch ( final RuntimeException e ) {
            LOG.warn( "Page {} could not be read: {}", pageName, e.getMessage() );
            return true;
        }
    }

    /**
     * @param raw what {@code getPureText} returned for {@code page}
     * @return true when {@code raw} stands for a failed read rather than the page's text
     */
    static boolean readFailed( final PageManager pageManager, final Page page, final String raw ) {
        if ( raw != null && !raw.isEmpty() ) {
            return false;
        }
        try {
            return pageManager.getPageText( page.getName(), page.getVersion() ) == null;
        } catch ( final ProviderException | RuntimeException e ) {
            LOG.warn( "Page {} could not be read, so it was indexed without its text: {}", page.getName(),
                    e.getMessage() );
            return true;
        }
    }
}
