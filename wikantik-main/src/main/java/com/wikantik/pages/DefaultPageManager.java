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
package com.wikantik.pages;

import org.apache.commons.lang3.ArrayUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.api.core.Acl;
import com.wikantik.api.core.AclEntry;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.api.spi.Wiki;
import com.wikantik.api.pages.PageSorter;
import com.wikantik.api.pages.SaveGuard;
import com.wikantik.api.pages.SaveOutcome;
import com.wikantik.auth.WikiPrincipal;
import com.wikantik.auth.WikiSecurityException;
import com.wikantik.auth.user.UserProfile;
import com.wikantik.event.WikiEvent;
import com.wikantik.event.WikiEventManager;
import com.wikantik.event.WikiPageEvent;
import com.wikantik.event.WikiSecurityEvent;
import com.wikantik.page.subsystem.lifecycle.DefaultPageLifecycle;
import com.wikantik.page.subsystem.lifecycle.DefaultPageRepository;
import com.wikantik.page.subsystem.lifecycle.PageDeleteGuard;
import com.wikantik.page.subsystem.lifecycle.PageLifecycle;
import com.wikantik.page.subsystem.lifecycle.PageRepository;
import com.wikantik.ui.CommandResolver;

import java.security.Permission;
import java.security.Principal;
import java.util.Collection;
import java.util.Date;
import java.util.Enumeration;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Properties;
import java.util.Set;


/**
 * Manages the WikiPages. This class functions as a thin façade that delegates to two
 * internal helpers: {@link PageRepository} (storage access) and {@link PageLifecycle}
 * (save orchestration).
 *
 * <p>All implementation logic lives in those helpers; this class holds only wiring,
 * the {@code actionPerformed} ACL-update listener, and {@link #renamedAcl}.</p>
 *
 * @since 2.0
 */
public class DefaultPageManager implements com.wikantik.api.managers.PageManager {

    private static final Logger LOG = LogManager.getLogger( DefaultPageManager.class );

    private final Engine         engine;
    private final PageRepository repository;
    private final PageLifecycle  lifecycle;

    // pageSorter is initialized here so the test-seam ctor can skip props parsing
    // and the production ctor can call pageSorter.initialize(props) before building helpers.
    private final PageSorter pageSorter = new PageSorter();

    /**
     * Creates a new PageManager, resolving managers from the engine.
     *
     * @param newEngine Engine instance
     * @param props  Properties to use for initialization
     * @throws NoSuchElementException {@value #PROP_PAGEPROVIDER} property not found on Engine properties
     * @throws WikiException If anything goes wrong, you get this.
     */
    public DefaultPageManager( final Engine newEngine, final Properties props ) throws NoSuchElementException, WikiException {
        this( newEngine, props,
              com.wikantik.page.subsystem.PageSubsystemFactory.buildProvider( newEngine, props ) );
    }

    /**
     * Constructor used by the engine boot path. The {@link PageProvider} chain is built by
     * {@link com.wikantik.page.subsystem.PageSubsystemFactory#buildProvider};
     * this constructor receives the pre-built chain and just wires the
     * page-manager state around it.
     *
     * @param newEngine     Engine instance
     * @param props         Properties to use for initialization
     * @param pageProvider  Pre-built {@link PageProvider} chain (already initialized)
     */
    public DefaultPageManager( final Engine newEngine, final Properties props,
                               final PageProvider pageProvider ) throws NoSuchElementException {
        this.engine = newEngine;
        final CommandResolver commandResolver = com.wikantik.core.subsystem.CoreSubsystemBridge.fromLegacyEngine( newEngine ).commandResolver();
        pageSorter.initialize( props );

        this.repository  = new DefaultPageRepository( newEngine, commandResolver, pageProvider, pageSorter, this );
        this.lifecycle   = new DefaultPageLifecycle( newEngine, repository );
    }

    /**
     * Package-private test-only constructor that bypasses provider initialization entirely.
     * Accepts a pre-built PageProvider so tests can use mocks without hitting the filesystem.
     *
     * @param newEngine         Engine instance (may be a mock)
     * @param commandResolver   the CommandResolver (may be a mock)
     * @param pageProvider      Pre-built PageProvider (may be a mock)
     */
    DefaultPageManager( final Engine newEngine,
                        final CommandResolver commandResolver,
                        final PageProvider pageProvider ) {
        this.engine      = newEngine;
        this.repository  = new DefaultPageRepository( newEngine, commandResolver, pageProvider, pageSorter, this );
        this.lifecycle   = new DefaultPageLifecycle( newEngine, repository );
    }

    // -------------------------------------------------------------------------
    // Accessors for PageSubsystemFactory
    // -------------------------------------------------------------------------

    /** Returns the internal {@link PageRepository}. */
    public PageRepository getRepository() { return repository; }

    /** Returns the internal {@link PageLifecycle}. */
    public PageLifecycle getLifecycle() { return lifecycle; }

    // -------------------------------------------------------------------------
    // Engine accessor (kept for subclass use and internal ACL listener)
    // -------------------------------------------------------------------------

    protected Engine getEngine() {
        return engine;
    }

    // -------------------------------------------------------------------------
    // PageManager façade — one-liner delegates
    // -------------------------------------------------------------------------

    @Override public PageProvider getProvider()                                                  { return repository.getProvider(); }
    @Override public Collection<Page> getAllPages() throws ProviderException                     { return repository.getAllPages(); }
    @Override public String getPageText( final String n, final int v ) throws ProviderException  { return repository.getPageText( n, v ); }
    @Override public String getPureText( final String p, final int v )                           { return repository.getPureText( p, v ); }
    @Override public String getText( final String p, final int v )                               { return repository.getText( p, v ); }
    @Override public void putPageText( final Page p, final String c ) throws ProviderException   { lifecycle.putPageText( p, c ); }
    @Override public Page getPage( final String p )                                              { return repository.getPage( p ); }
    @Override public Page getPage( final String p, final int v )                                 { return repository.getPage( p, v ); }
    @Override public Page getPageWithoutMetadata( final String p, final int v )                  { return repository.getPageWithoutMetadata( p, v ); }
    @Override public Page getPageInfo( final String n, final int v ) throws ProviderException    { return repository.getPageInfo( n, v ); }
    @Override public <T extends Page> List<T> getVersionHistory( final String n )                { return repository.getVersionHistory( n ); }
    @Override public String getCurrentProvider()                                                 { return repository.getCurrentProvider(); }
    @Override public String getProviderDescription()                                             { return repository.getProviderDescription(); }
    @Override public int getTotalPageCount()                                                     { return repository.getTotalPageCount(); }
    @Override public Set<Page> getRecentChanges()                                               { return repository.getRecentChanges(); }
    @Override public Set<Page> getRecentChanges( final Date since )                             { return repository.getRecentChanges( since ); }
    @Override public boolean pageExists( final String n ) throws ProviderException               { return repository.pageExists( n ); }
    @Override public boolean pageExists( final String n, final int v ) throws ProviderException  { return repository.pageExists( n, v ); }
    @Override public boolean wikiPageExists( final String p )                                    { return repository.wikiPageExists( p ); }
    @Override public boolean wikiPageExists( final String p, final int v ) throws ProviderException { return repository.wikiPageExists( p, v ); }
    /** From now on every page and version delete asks {@code guard} first. */
    public void guardDeletesWith( final PageDeleteGuard guard ) {
        if ( repository instanceof DefaultPageRepository defaultRepository ) {
            defaultRepository.guardDeletesWith( guard );
        } else {
            throw new IllegalStateException( "this page manager's repository takes no delete guard" );
        }
    }

    @Override public void deleteVersion( final Page p ) throws ProviderException                 { repository.deleteVersion( p ); }
    @Override public void deletePage( final String n ) throws ProviderException                  { repository.deletePage( n, null ); }
    @Override public void deletePage( final String n, final String actor ) throws ProviderException { repository.deletePage( n, actor ); }
    @Override public void deletePage( final Page p ) throws ProviderException                    { repository.deletePage( p, null ); }
    @Override public PageSorter getPageSorter()                                                  { return repository.getPageSorter(); }

    @Override public void saveText( final Context c, final String t ) throws WikiException       { lifecycle.saveText( c, t ); }
    @Override public SaveOutcome saveText( final Context c, final String t, final SaveGuard g )
            throws WikiException                                                                  { return lifecycle.saveText( c, t, g ); }

    // -------------------------------------------------------------------------
    // Event helper (retained for subclass / listener registration on *this*)
    // -------------------------------------------------------------------------

    protected final void fireEvent( final int type, final String pagename ) {
        if ( WikiEventManager.isListening( this ) ) {
            com.wikantik.core.subsystem.CoreSubsystemBridge.fromLegacyEngine( engine )
                .eventBus().fireEvent( this, new WikiPageEvent( engine, type, pagename ) );
        }
    }

    // -------------------------------------------------------------------------
    // actionPerformed — ACL rename listener
    // -------------------------------------------------------------------------

    /**
     * Listens for {@link WikiSecurityEvent#PROFILE_NAME_CHANGED} events. If a user
     * profile's name changes, each page ACL is inspected. If an entry contains a name
     * that has changed, it is replaced with the new one.
     *
     * <p><b>Unreachable today, deliberately.</b> No production path fires
     * {@code PROFILE_NAME_CHANGED}: only {@code DefaultUserManager.setUserProfile} does, and nothing calls it — the
     * profile endpoints ({@code PUT /api/auth/profile}, {@code PUT /admin/users/{login}}) save the profile directly.
     * Do not wire the event to them as this sweep stands: it replaces the old login, full name and wiki name with the
     * new <em>full name</em>, but ACL user entries match logins only, so a display-name change would turn a working
     * {@code [{ALLOW edit alice@x}]} into a rule that grants nobody. Wiring it needs a rework that substitutes the new
     * login (on a login rename) first. The rewrite itself ({@code AclManager.setPermissions}) keeps the frontmatter
     * and is pinned by {@code AclProfileRenameRoundTripTest} and {@code DefaultAclManagerCITest}.</p>
     */
    @Override
    public void actionPerformed( final WikiEvent event ) {
        if ( !( event instanceof WikiSecurityEvent se ) ) {
            return;
        }

        if ( se.getType() == WikiSecurityEvent.PROFILE_NAME_CHANGED ) {
            final UserProfile[] profiles = (UserProfile[]) se.getTarget();
            final Principal[] oldPrincipals = { new WikiPrincipal( profiles[ 0 ].getLoginName() ),
                                                new WikiPrincipal( profiles[ 0 ].getFullname() ),
                                                new WikiPrincipal( profiles[ 0 ].getWikiName() ) };
            final Principal newPrincipal = new WikiPrincipal( profiles[ 1 ].getFullname() );

            // Examine each page ACL
            try {
                int pagesChanged = 0;
                final Collection<Page> pages = getAllPages();
                for ( final Page page : pages ) {
                    final Acl renamed = renamedAcl( page, oldPrincipals, newPrincipal );
                    if ( renamed != null ) {
                        // If the Acl needed changing, change it now
                        try {
                            com.wikantik.auth.subsystem.AuthSubsystemBridge.fromLegacyEngine( engine ).aclManager().setPermissions( page, renamed );
                        } catch ( final WikiSecurityException e ) {
                            LOG.error( "Could not change page ACL for page {}: {}", page.getName(), e.getMessage(), e );
                        }
                        pagesChanged++;
                    }
                }
                LOG.info( "Profile name change for '{}' caused {} page ACLs to change also.", newPrincipal, pagesChanged );
            } catch ( final ProviderException e ) {
                // Oooo! This is really bad...
                LOG.error( "Could not change user name in Page ACLs because of Provider error:{}", e.getMessage(), e );
            }
        }
    }

    /**
     * For a single wiki page, the enforced Acl with every entry matching a supplied array of Principals given to a new
     * Principal instead. The enforced Acl itself is not changed (it is shared and cached); the result is a new one.
     *
     * @param page          the wiki page whose Acl is to be renamed
     * @param oldPrincipals an array of Principals to replace
     * @param newPrincipal  the Principal that should receive the old Principals' permissions
     * @return the renamed Acl, or {@code null} when no entry matched
     */
    protected Acl renamedAcl( final Page page, final Principal[] oldPrincipals, final Principal newPrincipal ) {
        final Acl enforced = com.wikantik.auth.subsystem.AuthSubsystemBridge.fromLegacyEngine( engine ).aclManager().getPermissions( page );
        if ( enforced == null ) {
            return null;
        }
        final Acl renamed = Wiki.acls().acl();
        boolean changed = false;
        for ( final Enumeration<AclEntry> entries = enforced.aclEntries(); entries.hasMoreElements(); ) {
            final AclEntry entry = entries.nextElement();
            final boolean matches = ArrayUtils.contains( oldPrincipals, entry.getPrincipal() );
            changed |= matches;
            final Principal principal = matches ? newPrincipal : entry.getPrincipal();
            AclEntry target = renamed.getAclEntry( principal );
            if ( target == null ) {
                target = Wiki.acls().entry();
                target.setPrincipal( principal );
                renamed.addEntry( target );
            }
            for ( final Enumeration<Permission> permissions = entry.permissions(); permissions.hasMoreElements(); ) {
                target.addPermission( permissions.nextElement() );
            }
        }
        return changed ? renamed : null;
    }
}
