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
package com.wikantik.api.managers;

import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.filters.PageFilter;
import com.wikantik.api.modules.InternalModule;
import com.wikantik.event.WikiEventListener;

import java.util.Collection;
import java.util.Set;

/**
 *  Keeps track of wikipage references:
 *  <ul>
 *  <li>What pages a given page refers to</li>
 *  <li>What pages refer to a given page</li>
 *  </ul>
 *
 *  When a page is added or edited, its references are parsed, a Collection is received, and we crudely replace anything previous with
 *  this new Collection. We then check each referenced page name and make sure they know they are referred to by the new page.
 *  <p>
 *  Based on this information, we can perform non-optimal searches for e.g. unreferenced pages, top ten lists, etc.
 *  <p>
 *  The owning class must take responsibility of filling in any pre-existing information, probably by loading each and every WikiPage
 *  and calling this class to update the references when created.
 */
public interface ReferenceManager extends PageFilter, InternalModule, WikiEventListener {

    /**
     * Returns whether the ReferenceManager has completed its initialization.
     * During startup, the ReferenceManager may be accessed before initialization
     * completes. Callers can use this method to check if full reference data
     * is available. Until then the {@code find*} methods answer with whatever has been indexed so far.
     *
     * @return true if initialization has completed, false otherwise. The default implementation always returns true.
     */
    default boolean isInitialized() {
        return true;
    }

    /**
     *  Initializes the entire reference manager with the initial set of pages from the collection.
     *
     *  @param pages A collection of all pages you want to be included in the reference count.
     *  @since 2.2
     *  @throws ProviderException If reading of pages fails.
     */
    void initialize( final Collection< Page > pages ) throws ProviderException;

    /**
     *  Scans the raw text of a page and returns the names of the wiki pages it links to. Markdown links, native
     *  {@code [[ ]]} links and embeds, rendered-fence click targets and the frontmatter {@code related} list all count;
     *  links inside reader comments do not. Does not change the index: pass the result to
     *  {@link #updateReferences(String, Collection)} for that.
     *
     *  @param page The page being scanned; used to resolve names of its own attachments
     *  @param pagedata The raw page contents, frontmatter included
     *  @return the referenced names, without duplicates, in order of discovery. Never null.
     */
    Collection< String > scanWikiLinks( final Page page, final String pagedata );

    /**
     * Removes a deleted page from the index: the page's own outbound references go, and it is dropped from the
     * referrer set of every page it linked to. Its own referrers stay recorded, so it still shows up in
     * {@link #findUncreated()} while other pages link to it.
     *
     *  @param page The page that was deleted; only its name is used.
     */
    void pageRemoved( final Page page );

    /**
     *  Re-reads the latest text of the given page from the page manager, scans it and updates its references.
     *
     *  @param page wiki page for which references should be updated; only its name is used
     */
    void updateReferences( final Page page );

    /**
     *  Replaces the outbound references of a new or edited page with {@code references} and records the page as a referrer
     *  of each of them, creating entries for targets that do not exist yet. Names are resolved through
     *  {@link com.wikantik.api.core.Engine#getFinalPageName(String)} aliases. This is the method to call at run time when a page has been created or saved.
     *
     *  @param page Name of the page to update.
     *  @param references The names of the pages this page links to; duplicates collapse. Not null.
     */
    void updateReferences( final String page, final Collection<String> references );

    /**
     * Forgets a page altogether: removes it from the referrer set of every page it linked to and drops both its outbound
     * references and its own referrer entry, so other pages that still link to it no longer count as its referrers.
     * Unlike {@link #pageRemoved(Page)} it also discards the record of who links to this page.
     *
     * @param pagename  Name of the page to clear references for; resolved through aliases first.
     */
    void clearPageEntries( String pagename );


    /**
     *  Finds all pages that no other page links to, with plural variants counted as the same page when plural matching is on.
     *  Costs a linear scan of the index.
     *
     *  @return A new list of page names in no particular order; the caller may modify it. Never null.
     */
    Collection< String > findUnreferenced();

    /**
     * Finds the names that some page links to but that do not exist as pages. Costs a linear scan of the index plus one
     * existence check per distinct link target. Each name is listed once; who referred to it is not reported.
     *
     * @return A new sorted collection of page names that the caller may modify. Never null.
     */
    Collection< String > findUncreated();

    /**
     * Finds all pages that refer to this page. When English plural matching is on, the referrers of the singular and
     * plural spelling are merged. The name is used as given: aliases are not resolved (see {@link #findReferredBy(String)}).
     *
     * @param pagename The page to find referrers for.
     * @return A copy of the referrers, sorted, which the caller may modify and which does not follow later changes.
     *         Empty (and then immutable) if the page does not exist, has no referrers, or is not indexed yet.
     *         Never null.
     */
    Set< String > findReferrers( String pagename );

    /**
     *  Returns all pages that refer to this page, looked up by the name the page is finally known by (aliases are resolved
     *  first). Unlike {@link #findReferrers(String)} it does not merge plural spellings, and it distinguishes "no entry"
     *  from "no referrers".
     *
     * @param pageName Page name to query.
     * @return A copy of the referrers, sorted, which the caller may modify and which does not follow later changes; empty
     *         if the page is known but nothing links to it. Null if the page has no entry, that is, it is neither
     *         an indexed page nor a link target, or has not been indexed yet. Callers must handle null.
     * @since 2.2.33
     */
    Set< String > findReferredBy( String pageName );

    /**
     *  Returns all pages that this page refers to.  You can use this as a quick way of getting the links from a page, but note
     *  that it does not link any InterWiki, image, or external links.  It does contain attachments, though.
     *  <p>
     *  The page name is resolved through aliases first. The result is a sorted copy of the index entry, which the caller may
     *  modify and which does not follow later changes. Each target appears once, however often the page links to it.
     *
     * @param pageName Page name to query
     * @return The names of the pages that this page refers to, sorted. Empty if the page does not exist, has not been
     *         indexed yet, or if the ReferenceManager has not yet been initialized. Never null.
     * @since 2.2.33
     */
    Collection< String > findRefersTo( String pageName );

    /**
     *  Returns a list of all pages that the ReferenceManager knows about. This should be roughly equivalent to
     *  PageManager.getAllPages(), but without the potential disk access overhead.  Note that this method is not guaranteed
     *  to return a Set of really all pages (especially during startup), but it is very fast.
     *
     *  @return A copy, in no particular order, which the caller may modify, of the names of the pages that have an
     *          outbound-reference entry.
     *  @since 2.3.24
     */
    Set< String > findCreated();

}
