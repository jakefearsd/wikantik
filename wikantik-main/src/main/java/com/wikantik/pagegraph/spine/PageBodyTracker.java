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

/**
 * Told by {@link DefaultStructuralIndexService} what it reads of each page, so that a record of page bodies can be
 * kept current from the same places the index is. Every call runs under the index's monitor, so calls for one wiki
 * never overlap. An implementation never throws: a failure to record must not fail the save, delete or rebuild.
 */
public interface PageBodyTracker {

    /**
     * A page was read after a save, a rename or a change in the page store.
     *
     * @param slug        the page's name
     * @param canonicalId the id its frontmatter carries, or {@code null} when it has none
     * @param version     the version read
     * @param text        the whole stored text, frontmatter included
     */
    void pageRead( String slug, String canonicalId, int version, String text );

    /** The page is no longer in the page store. */
    void pageGone( String slug );

    /** Starts a check of every page, for a rebuild of the index. */
    Check startCheck();

    /** One check of the whole corpus: told of every page, then finished. */
    interface Check {

        /** As {@link PageBodyTracker#pageRead}. */
        void pageRead( String slug, String canonicalId, int version, String text );

        /** The page exists but could not be read, so what is recorded of it must stay. */
        void pageUnread( String slug );

        /** Every page has been told of. */
        void finish();
    }
}
