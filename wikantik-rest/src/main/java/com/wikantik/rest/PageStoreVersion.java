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

import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.managers.PageManager;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Collection;
import java.util.Date;

/**
 * A fingerprint of the page store as this JVM sees it: it changes whenever a page is saved, deleted, renamed or
 * created. The admin full-corpus audits (broken block references, frontmatter issues, pages without frontmatter,
 * derived status) are pure functions of the page texts, so a result is valid exactly as long as this value is the one
 * it was computed under; see {@link ScanCache#get(long, long, java.util.function.Supplier)}.
 *
 * <p>It is read from the page manager's listing (name, version and last-modified of every page; the caching provider
 * serves it from memory, so this is microseconds per thousand pages, against the seconds a scan takes). That is the
 * same source the scans read, on the active container and on a standby alike: a standby's listing moves when its
 * catch-up processes a change the active wrote, which is also when its page texts move, so a standby never pairs a
 * new version with old text or the reverse. The per-page terms are combined commutatively (sum of mixed hashes), so
 * the listing order does not matter, and the page count is mixed in so a deletion always changes the value.</p>
 */
final class PageStoreVersion {

    private static final Logger LOG = LogManager.getLogger( PageStoreVersion.class );

    private PageStoreVersion() {
    }

    /**
     * The current version of {@code pm}'s page store. When the listing cannot be read the result is unique to the
     * call, so nothing computed under it is ever reused.
     */
    static long of( final PageManager pm ) {
        if ( pm == null ) {
            return System.nanoTime();
        }
        final Collection< Page > pages;
        try {
            pages = pm.getAllPages();
        } catch ( final ProviderException | RuntimeException e ) {
            LOG.warn( "Page store version unavailable, so no cached audit result is reused this time: {}", e.getMessage(), e );
            return System.nanoTime();
        }
        long sum = 0L;
        for ( final Page p : pages ) {
            final Date modified = p.getLastModified();
            sum += mix( p.getName().hashCode(), p.getVersion(), modified == null ? 0L : modified.getTime() );
        }
        return sum * 31L + pages.size();
    }

    /** A 64-bit mix (splitmix64 finaliser) of one page's identity, version and modification time. */
    private static long mix( final int nameHash, final int version, final long modifiedMillis ) {
        long z = ( (long) nameHash << 32 ) ^ ( version * 0x9E3779B97F4A7C15L ) ^ ( modifiedMillis * 0xBF58476D1CE4E5B9L );
        z = ( z ^ ( z >>> 30 ) ) * 0xBF58476D1CE4E5B9L;
        z = ( z ^ ( z >>> 27 ) ) * 0x94D049BB133111EBL;
        return z ^ ( z >>> 31 );
    }
}
