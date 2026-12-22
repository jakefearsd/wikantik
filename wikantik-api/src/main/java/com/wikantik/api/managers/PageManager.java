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

import com.wikantik.api.core.Context;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.api.pages.PageSorter;
import com.wikantik.api.pages.SaveGuard;
import com.wikantik.api.pages.SaveOutcome;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.event.WikiEventListener;

import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Set;


public interface PageManager extends WikiEventListener {

    /** The property value for setting the current page provider.  Value is {@value}. */
    String PROP_PAGEPROVIDER = "wikantik.pageProvider";

    /**
     * Returns the page provider currently in use.
     *
     * @return A WikiPageProvider instance.
     */
    PageProvider getProvider();

    /**
     * Returns all pages in the order the provider lists them, which is unspecified; attachments are not included.
     * If you need just the page names, please see {@link ReferenceManager#findCreated()}, which is probably a lot
     * faster.  This method may cause repository access.
     *
     * @return A Collection of WikiPage objects, as handed out by the provider; treat it as read-only.
     * @throws ProviderException If the backend has problems.
     */
    Collection< Page > getAllPages() throws ProviderException;

    /**
     * Fetches the page text from the repository.  This method also does some sanity checks, like checking for the pageName validity, etc.
     * Also, if the page repository has been modified externally, it is smart enough to handle such occurrences.
     *
     * @param pageName The name of the page to fetch.
     * @param version  The version to find
     * @return The page content as a raw string
     * @throws ProviderException If the backend has issues, or the name is null or empty.
     */
    String getPageText( String pageName, int version ) throws ProviderException;

    /**
     *  Returns the pure text of a page, no conversions.  Use this if you are writing something that depends on the parsing
     *  of the page. Note that you should always check for page existence through pageExists() before attempting to fetch
     *  the page contents.
     *
     *  This method is pretty similar to {@link #getPageText(String, int)}, except that it doesn't throw {@link ProviderException},
     *  it logs (at error level) and swallows them.
     *
     *  @param page The name of the page to fetch.
     *  @param version If {@link PageProvider#LATEST_VERSION}, then uses the latest version.
     *  @return The page contents.  If the page does not exist or the provider fails, returns an empty string. Never null.
     */
    String getPureText( String page, int version );

    /**
     *  Returns the pure text of a page, no conversions.  Use this if you are writing something that depends on the parsing
     *  the page. Note that you should always check for page existence through pageExists() before attempting to fetch
     *  the page contents.
     *
     *  This method is pretty similar to {@link #getPageText(String, int)}, except that it doesn't throw {@link ProviderException},
     *  it logs and swallows them.
     *
     *  @param page A handle to the WikiPage; its name and version select the text
     *  @return String of WikiText; empty if the page does not exist. Never null.
     *  @since 2.1.13
     */
    default String getPureText( final Page page ) {
        return getPureText( page.getName(), page.getVersion() );
    }

    /**
     *  Returns the text of the given version of a page with the characters {@code &}, {@code <}, {@code >} and {@code "}
     *  replaced by their HTML entities, thus making it suitable for inclusion on an HTML page.  If you want to have the page
     *  text without any conversions, use {@link #getPureText(String, int)}.
     *
     * @param page WikiName of the page to fetch
     * @param version  Version of the page to fetch
     * @return The escaped text; empty if the page does not exist. Never null.
     */
    String getText( String page, int version );

    /**
     *  Returns the text of the latest version of a page with the characters {@code &}, {@code <}, {@code >} and {@code "}
     *  replaced by their HTML entities, thus making it suitable for inclusion on an HTML page.  If you want to have the page
     *  text without any conversions, use {@link #getPureText(String, int)}.
     *
     *  @param page WikiName of the page to fetch.
     *  @return WikiText.
     */
    default String getText( final String page ) {
        return getText( page, PageProvider.LATEST_VERSION );
    }

    /**
     *  Returns the text of the page and version that {@code page} names, with the characters {@code &}, {@code <},
     *  {@code >} and {@code "} replaced by their HTML entities, thus making it suitable for inclusion on an HTML page.
     *  If you want to have the page text without any conversions, use {@link #getPureText(Page)}.
     *
     *  @since 1.9.15.
     *  @param page A page reference (not an attachment)
     *  @return The escaped page content; empty if the page does not exist. Never null.
     *  @see PageManager#getPureText(Page)
     */
    default String getText( final Page page ) {
        return getText( page.getName(), page.getVersion() );
    }

    /**
     *  Writes the WikiText of a page into the page repository. Runs pre-save filters,
     *  saves the page text, runs post-save filters, and reindexes the page.
     *
     *  @since 2.1.28
     *  @param context The current WikiContext
     *  @param text    The Wiki markup for the page.
     *  @throws WikiException if the save operation encounters an error.
     *  Individual PageFilters, such as the {@link com.wikantik.filters.SpamFilter} may also throw a
     *  {@link com.wikantik.api.exceptions.RedirectException}.
     */
    void saveText( Context context, String text ) throws WikiException;

    /**
     * Saves the page text after evaluating {@code guard} atomically with the write. {@code DefaultPageManager} holds a
     * per-page lock across the guard check and the write, and reports an unchanged outcome for identical text.
     *
     * <p>The guard is evaluated twice: before the pre-save filters, so that a stale save fails fast without running them, and
     * again under the lock just before the write, which is the check that counts. A failing guard throws from here and
     * writes nothing.</p>
     *
     * <p>The default implementation (for test doubles) is <b>not atomic</b>: it checks the guard, then saves, then reads
     * the latest version, so a concurrent save can land in between and the reported version may not be the one this
     * call wrote. It also <b>never reports unchanged</b>: {@link SaveOutcome#unchanged()} is always {@code false}.</p>
     *
     * @param context the current context; its page names the page to save
     * @param text    the wiki markup for the page
     * @param guard   the precondition to check; {@link SaveGuard#NONE} for none
     * @return the version this call wrote (or the existing latest version when nothing changed)
     * @throws WikiException if the guard fails or the save encounters an error, as for {@link #saveText(Context, String)}
     */
    default SaveOutcome saveText( final Context context, final String text, final SaveGuard guard ) throws WikiException {
        final String name = context.getPage().getName();
        guard.check( getPage( name ), getPureText( name, PageProvider.LATEST_VERSION ) );
        saveText( context, text );
        final Page latest = getPage( name );
        return new SaveOutcome( latest, latest == null ? 0 : latest.getVersion(), false );
    }

    /**
     * Puts the page text into the repository.  Note that this method does NOT run the save filters, take the page lock,
     * or update the search index and reference data, and therefore you should always use
     * {@link #saveText(Context, String)} unless you do those yourself.
     *
     * @param page    Page to save
     * @param content Wikimarkup to save
     * @throws ProviderException If something goes wrong in the saving phase, or the page name is null or empty
     */
    void putPageText( Page page, String content ) throws ProviderException;

    /**
     *  Finds the corresponding WikiPage object based on the page name.  It always finds
     *  the latest version of a page.
     *
     *  @param pagereq The name of the page to look for.
     *  @return A WikiPage object, or null, if the page by the name could not be found. An attachment is found too, by its full
     *          name. A provider failure is logged and answered with null.
     */
    Page getPage( String pagereq );

    /**
     *  Finds the corresponding WikiPage object base on the page name and version.
     *
     *  @param pagereq The name of the page to look for.
     *  @param version The version number to look for.  May be WikiProvider.LATEST_VERSION,
     *  in which case it will look for the latest version (and this method then becomes
     *  the equivalent of getPage(String).
     *
     *  @return A WikiPage object, or null, if the page could not be found; or if there
     *  is no such version of the page. An attachment is found too, by its full name.
     *  A provider failure is logged and answered with null.
     *  @since 1.6.7
     */
    Page getPage( String pagereq, int version );

    /**
     *  Like {@link #getPage(String, int)}, but does NOT guarantee that the returned page's
     *  frontmatter has been parsed. Provider-native fields (name, version, lastModified, acl)
     *  are populated as usual, but {@code hasMetadata()} may be {@code false} and
     *  {@code getAttribute()} may return {@code null} for frontmatter-derived variables
     *  (e.g. {@code [{SET}]}-style page variables, ALIAS/REDIRECT).
     *
     *  <p>Use this only when the caller needs identity/ACL/lastModified and nothing else —
     *  e.g. filtering search hits for viewability, or bulk viewability checks — where forcing
     *  a full markup parse just to populate unused attributes would be wasted work. Anything
     *  that needs page variables must use {@link #getPage(String, int)} instead.</p>
     *
     *  <p>The default implementation simply delegates to {@link #getPage(String, int)}, so
     *  existing implementations and mocks are unaffected until they choose to override this
     *  method with a cheaper path.</p>
     *
     *  @param pageName The name of the page to look for.
     *  @param version The version number to look for.  May be WikiProvider.LATEST_VERSION.
     *  @return A WikiPage object, or null, if the page could not be found; or if there
     *  is no such version of the page.
     */
    default Page getPageWithoutMetadata( final String pageName, final int version ) {
        return getPage( pageName, version );
    }

    /**
     * Finds a WikiPage object describing a particular page and version.
     *
     * @param pageName The name of the page
     * @param version  A version number
     * @return A WikiPage object, or null, if the page does not exist
     * @throws ProviderException If there is something wrong with the page name or the repository
     */
    Page getPageInfo( String pageName, int version ) throws ProviderException;

    /**
     * Gets a version history of page.  Each element in the returned List is a WikiPage.
     *
     * @param pageName The name of the page or attachment to fetch history for
     * @return If the page does not exist or there's some problem retrieving the version history (a provider failure is logged), returns null,
     *         otherwise a List of WikiPages / Attachments, each corresponding to a different revision of the page / attachment.
     */
    < T extends Page > List< T > getVersionHistory( String pageName );

    /**
     *  Returns the provider name.
     *
     *  @return The full class name of the current page provider.
     */
    String getCurrentProvider();

    /**
     * Returns a human-readable description of the current provider.
     *
     * @return A human-readable description.
     */
    String getProviderDescription();

    /**
     * Returns the total count of all pages in the repository, attachments excluded. This
     * method is equivalent of calling getAllPages().size(), but
     * it logs and swallows the ProviderException and returns -1 instead of
     * any problems.
     *
     * @return The number of pages, or -1, if there is an error.
     */
    int getTotalPageCount();

    /**
     *  Returns a Collection of WikiPages, sorted in time order of last change (i.e. first object is the most recently changed).
     *  This method also includes attachments.
     *
     *  @return A new sorted Set of Page objects, which the caller may modify; empty if the provider fails (the failure is logged).
     */
    Set< Page > getRecentChanges();

    /**
     *  Returns pages and attachments changed since the given date,
     *  sorted most-recent-first. This method also includes attachments.
     *
     *  @param since Only include changes on or after this date.
     *  @return A new Set of Page objects sorted by last modification date as for {@link #getRecentChanges()}; empty if the
     *          provider fails.
     */
    Set< Page > getRecentChanges( Date since );

    /**
     * Returns true, if the page exists (any version) on the underlying WikiPageProvider.
     *
     * @param pageName Name of the page.
     * @return A boolean value describing the existence of a page
     * @throws ProviderException If the backend fails or the name is illegal.
     */
    boolean pageExists( String pageName ) throws ProviderException;

    /**
     * Checks for existence of a specific page and version on the underlying WikiPageProvider.
     *
     * @param pageName Name of the page
     * @param version  The version to check
     * @return <code>true</code> if the page exists, <code>false</code> otherwise
     * @throws ProviderException If backend fails or name is illegal
     * @since 2.3.29
     */
    boolean pageExists( String pageName, int version ) throws ProviderException;

    /**
     *  Checks for existence of a specific page and version denoted by a WikiPage on the underlying WikiPageProvider.
     *
     *  @param page A WikiPage object describing the name and version.
     *  @return true, if the page (or alias, or attachment) exists.
     *  @throws ProviderException If something goes badly wrong.
     *  @since 2.0
     */
    default boolean pageExists( final Page page ) throws ProviderException {
        return page != null && pageExists( page.getName(), page.getVersion() );
    }

    /**
     *  Returns true, if the requested page (or an alias) exists.  Will consider any version as existing. Will check for all types of
     *  WikiPages: wiki pages themselves, attachments and special pages (the configured special-page names, which have no
     *  page of their own). Provider failures while looking for an attachment are swallowed.
     *
     *  @param page WikiName of the page.
     *  @return true, if page (or attachment) exists.
     */
    boolean wikiPageExists( String page );

    /**
     *  Returns true, if the requested page (or an alias) exists with the requested version. Will check for all types of
     *  WikiPages: wiki pages themselves, attachments and special pages (the configured special-page names, which have no
     *  page of their own).
     *
     *  @param page Page name
     *  @param version Page version
     *  @return True, if page (or alias, or attachment) exists
     *  @throws ProviderException If the provider fails.
     */
    boolean wikiPageExists( String page, int version ) throws ProviderException;

    /**
     *  Returns true, if the requested page (or an alias) exists, with the specified version in the WikiPage. Will check for all types of
     *  WikiPages: wiki pages themselves, attachments and special pages (the configured special-page names, which have no
     *  page of their own).
     *
     *  @param page A WikiPage object describing the name and version.
     *  @return true, if the page (or alias, or attachment) exists.
     *  @throws ProviderException If something goes badly wrong.
     *  @since 2.0
     */
    default boolean wikiPageExists( final Page page ) throws ProviderException {
        return page != null && wikiPageExists( page.getName(), page.getVersion() );
    }

    /**
     * Deletes only a specific version of a WikiPage.
     *
     * @param page The page to delete.
     * @throws ProviderException if the page fails
     */
    void deleteVersion( Page page ) throws ProviderException;

    /**
     *  Deletes a page or an attachment completely, including all versions and, for a page, its attachments.  If the page does not exist, does nothing.
     *
     * @param pageName The name of the page.
     * @throws ProviderException If something goes wrong.
     */
    void deletePage( String pageName ) throws ProviderException;

    /**
     * As {@link #deletePage(String)}, recording who deleted the page: {@code actor} is carried on the
     * {@code PAGE_DELETED} event and so reaches the audit trail. Pass the login name (never a display name), or
     * {@code null} for work the system does itself. The default ignores the actor.
     *
     * @param pageName The name of the page.
     * @param actor    login name of the user or agent causing the delete, or {@code null}
     * @throws ProviderException If something goes wrong.
     */
    default void deletePage( final String pageName, final String actor ) throws ProviderException {
        deletePage( pageName );
    }

    /**
     * Deletes an entire page, all versions, all traces. Announces the deletion to event listeners
     * but, unlike {@link #deletePage(String)}, does not delete the page's attachments.
     *
     * @param page The WikiPage to delete
     * @throws ProviderException If the repository operation fails
     */
    void deletePage( Page page ) throws ProviderException;

    /**
     * Returns the configured {@link PageSorter}.
     *
     * @return the configured {@link PageSorter}.
     */
    PageSorter getPageSorter();

}
