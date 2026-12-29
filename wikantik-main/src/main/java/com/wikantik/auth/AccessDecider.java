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
package com.wikantik.auth;

import com.wikantik.api.core.Acl;
import com.wikantik.api.core.Page;
import com.wikantik.api.core.Session;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.auth.acl.UnresolvedPrincipal;
import com.wikantik.auth.permissions.AllPermission;
import com.wikantik.auth.permissions.PagePermission;
import com.wikantik.auth.permissions.PermissionFactory;

import java.security.Permission;
import java.security.Principal;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The pure (event-free) authorization decision of {@link DefaultAuthorizationManager}: the single source of truth for
 * both {@code checkPermission} (which fires and audits) and {@code isPermitted} (silent), plus the batch
 * {@code filterViewable} path and the private-cluster text check that share its order of rules.
 *
 * <p>Why it exists: the order of the checks is the security property, so it lives in one place. That order is:
 * no session or permission denies; the bootstrap administrator and AllPermission allow; the static policy must grant;
 * a non-page permission is then allowed; a page a private cluster hides is denied <em>before</em> the page's own ACL
 * is read, so a page ACL can only narrow access further; an absent page or empty ACL allows; otherwise the ACL
 * decides.</p>
 *
 * <p>Every overridable step ({@code checkStaticPermission}, {@code isPermitted}, {@code hasRoleOrPrincipal},
 * {@code resolvePrincipal}, {@code isPrivateClusterText}) is called on the {@code owner} passed in, the manager
 * whose public method is running, never on a captured reference, so a subclass or a test spy of the manager sees
 * every one of those calls.</p>
 */
final class AccessDecider {

    /**
     * Outcome of a pure (event-free) authorization evaluation. {@code reason} is null when allowed; otherwise one of
     * {@code no-session}, {@code policy-denied}, {@code admin-edit-only}, {@code private-cluster} or {@code acl-denied},
     * recorded as the {@code reason} attribute of the {@code ACCESS_DENIED} event (so these values are audit contract).
     */
    record Decision( boolean allowed, String reason ) {}

    private static final Decision ALLOWED = new Decision( true, null );

    /** Property naming the pages only an Admin may write: comma-separated, trimmed, case-sensitive page names. */
    static final String PROP_ADMIN_EDIT_ONLY = "wikantik.systemPages.adminEditOnly";

    /** Default of {@link #PROP_ADMIN_EDIT_ONLY}; also the value in force before {@link #configure} runs. */
    static final String DEFAULT_ADMIN_EDIT_ONLY = "Main";

    private static final String[] WRITE_ACTIONS = { "edit", "upload", "modify", "rename", "delete" };

    /** The pages only AllPermission may write; swapped whole by {@link #configure}. */
    private volatile Set< String > adminEditOnly = parsePageNames( DEFAULT_ADMIN_EDIT_ONLY );

    private final ManagerLookup managers;
    private final BootstrapAdminOverride bootstrap;
    private final PrivateClusterAccess privateClusters;

    AccessDecider( final ManagerLookup managers, final BootstrapAdminOverride bootstrap,
                   final PrivateClusterAccess privateClusters ) {
        this.managers = managers;
        this.bootstrap = bootstrap;
        this.privateClusters = privateClusters;
    }

    /** Reads the admin-edit-only page list; an explicit blank value restricts no page. */
    void configure( final Properties properties ) {
        adminEditOnly = parsePageNames( properties.getProperty( PROP_ADMIN_EDIT_ONLY, DEFAULT_ADMIN_EDIT_ONLY ) );
    }

    private static Set< String > parsePageNames( final String csv ) {
        return Arrays.stream( csv.split( "," ) ).map( String::trim ).filter( n -> !n.isEmpty() )
            .collect( Collectors.toUnmodifiableSet() );
    }

    /** True when {@code pagePerm} would write a page that only an Admin may write. */
    private boolean isAdminEditOnlyWrite( final PagePermission pagePerm ) {
        final String pageName = pagePerm.getPage();
        if( !adminEditOnly.contains( pageName ) ) {
            return false;
        }
        for( final String action : WRITE_ACTIONS ) {
            if( pagePerm.implies( new PagePermission( pagePerm.getWiki() + ":" + pageName, action ) ) ) {
                return true;
            }
        }
        return false;
    }

    /**
     * Pure authorization evaluation — no events fired. Unresolved ACL principals are resolved per decision; the
     * enforced ACL is never changed.
     */
    Decision decide( final AuthorizationManager owner, final Session session, final Permission permission ) {
        if( session == null || permission == null ) {
            return new Decision( false, "no-session" );
        }
        if ( bootstrap.matches( session ) ) {
            return ALLOWED;
        }
        final Permission allPermission = new AllPermission( managers.engine().getApplicationName() );
        if( owner.checkStaticPermission( session, allPermission ) ) {
            return ALLOWED;
        }
        if( !owner.checkStaticPermission( session, permission ) ) {
            return new Decision( false, "policy-denied" );
        }
        if( !( permission instanceof PagePermission pagePerm ) ) {
            return ALLOWED;
        }
        // Admins returned above, so everyone reaching here is refused a write to an admin-edit-only page.
        if( isAdminEditOnlyWrite( pagePerm ) ) {
            return new Decision( false, "admin-edit-only" );
        }
        final String pageName = pagePerm.getPage();
        // Metadata-free on purpose: the page below feeds ONLY aclManager().getPermissions()
        // and decideByAcl(). getPage() routes through CachingProvider.refreshMetadata, which
        // runs a full flexmark parse (plus a second inside collectLinks) to populate [{SET}]
        // page variables that no part of an authorization decision reads; inline
        // [{ALLOW ...}] ACLs are resolved by DefaultAclManager from the raw page text behind
        // its own version-keyed cache. filterViewable() loads pages the same way.
        //
        // Profiling (2026-09-25) measured refreshMetadata at 13.65% of ALL CPU, ~90% of it
        // reached through this line (checkPermission, isPermitted and DefaultLuceneSearcher.findPages).
        final Page page = managers.pageManager().getPageWithoutMetadata( pageName, PageProvider.LATEST_VERSION );
        // The private-cluster rule comes before the page's own rules, so a page rule can only narrow it (the
        // effective access is the intersection). AllPermission and the bootstrap admin returned above.
        if( privateClusters.hides( owner, session, page, PagePermission.VIEW_ACTION.equals( pagePerm.getActions() ) ) ) {
            return new Decision( false, "private-cluster" );
        }
        final Acl acl = ( page == null ) ? null : managers.aclManager().getPermissions( page );
        if( page == null || acl == null || acl.isEmpty() ) {
            return ALLOWED;
        }
        return decideByAcl( owner, session, permission, acl );
    }

    /**
     * Evaluates a non-empty page ACL: grants when the session matches any principal the ACL
     * lists for this permission. A still-unresolved principal is resolved again for this
     * decision only — the ACL is the shared, read-only enforced one (#104), never re-bound.
     */
    private static Decision decideByAcl( final AuthorizationManager owner, final Session session,
                                         final Permission permission, final Acl acl ) {
        final Principal[] aclPrincipals = acl.findPrincipals( permission );
        for( Principal aclPrincipal : aclPrincipals ) {
            if ( aclPrincipal instanceof UnresolvedPrincipal unresolvedPrincipal ) {
                // A name that named no one when the ACL was read may since have become a role, a
                // group or an account's login.
                aclPrincipal = owner.resolvePrincipal( unresolvedPrincipal.getName() );
            }
            if ( owner.hasRoleOrPrincipal( session, aclPrincipal ) ) {
                return ALLOWED;
            }
        }
        return new Decision( false, "acl-denied" );
    }

    /**
     * The pages of {@code pageNames} the session may view.
     * <p>Fast path: one blanket {@code <wiki>:*} view check per call; pages with
     * no ACL are then viewable without any per-page policy evaluation. Pages
     * carrying an ACL (and callers without the blanket grant) fall through to
     * the exact same per-page {@code isPermitted} decision.
     * <p><b>Correctness argument:</b> {@link #decide} allows a page iff
     * (AllPermission &or; bootstrap &or; static-grant) &and; (no-ACL &or; ACL-match).
     * {@code blanketView == true} means the session statically holds view on
     * {@code <wiki>:*}, which implies the static grant for every concrete page
     * (PagePermission implication), so for ACL-less pages the outcome is
     * "allowed" — identical to {@code decide()}. Every other combination falls
     * through to the unmodified per-page path. A page a private cluster hides from
     * this session never takes the fast path; the per-page decision denies it.
     */
    Set< String > filterViewable( final AuthorizationManager owner, final Session session,
                                  final Collection< String > pageNames ) {
        final Set< String > out = new HashSet<>();
        if ( session == null ) {
            return out;
        }
        final String wiki = managers.engine().getApplicationName();
        final boolean blanketView = owner.isPermitted( session, new PagePermission( wiki + ":*", "view" ) );
        for ( final String name : pageNames ) {
            // Deliberately skips the frontmatter parse: this page is used only for
            // ACL/permission checks below, never for page variables.
            final Page page = managers.pageManager().getPageWithoutMetadata( name, PageProvider.LATEST_VERSION );
            if ( blanketView && page != null && !privateClusters.hides( owner, session, page, true ) && hasNoAcl( page ) ) {
                out.add( name );
            } else if ( owner.isPermitted( session, viewPermission( page, name ) ) ) {
                out.add( name );
            }
        }
        return out;
    }

    private boolean hasNoAcl( final Page page ) {
        final Acl acl = managers.aclManager().getPermissions( page );
        return acl == null || acl.isEmpty();
    }

    /** The view permission the per-page path checks: the page's own, or one built from the name for a missing page. */
    private Permission viewPermission( final Page page, final String name ) {
        return ( page != null )
            ? PermissionFactory.getPagePermission( page, "view" )
            : new PagePermission( managers.engine().getApplicationName() + ":" + name, "view" );
    }

    /**
     * True when {@code pageText} is private-cluster text this session may not see. Administrators (AllPermission, or
     * the bootstrap administrator) are let in, as {@link #decide} lets them in before the rule is consulted; so are
     * members of the viewer groups.
     */
    boolean isHiddenByPrivateClusterText( final AuthorizationManager owner, final Session session,
                                          final String pageText ) {
        if( !owner.isPrivateClusterText( pageText ) ) {
            return false;
        }
        return !isAdministrator( owner, session )
                && ( session == null || !privateClusters.holdsViewerGroup( owner, session, privateClusters.gate() ) );
    }

    /**
     * True when the stored page {@code pageName} is in a private cluster this session is not let in to view: the
     * {@code private-cluster} denial of {@link #decide}, asked on its own. The administrator check comes last because
     * almost every page asked about is public.
     */
    boolean isHiddenByPrivateCluster( final AuthorizationManager owner, final Session session, final String pageName ) {
        if( !privateClusters.configured() ) {
            return false;
        }
        final Page page = managers.pageManager().getPageWithoutMetadata( pageName, PageProvider.LATEST_VERSION );
        return privateClusters.hides( owner, session, page, true ) && !isAdministrator( owner, session );
    }

    /** True for the bootstrap administrator and for a session holding {@code AllPermission}. */
    private boolean isAdministrator( final AuthorizationManager owner, final Session session ) {
        return session != null && ( bootstrap.matches( session )
                || owner.checkStaticPermission( session, new AllPermission( managers.engine().getApplicationName() ) ) );
    }

    /** Builds the {reason, authStatus, roles} attribute map attached to a denied event. */
    static Map<String, String> deniedAttributes( final Session session, final String reason ) {
        final Map<String, String> m = new LinkedHashMap<>();
        m.put( "reason", reason );
        if ( session == null ) {
            m.put( "authStatus", "none" );
            m.put( "roles", "" );
        } else {
            m.put( "authStatus", session.getStatus() );
            m.put( "roles", Arrays.stream( session.getRoles() )
                .map( Principal::getName ).collect( Collectors.joining( "," ) ) );
        }
        return m;
    }
}
