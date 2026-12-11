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
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.pagegraph.StructuralConflict;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** conflicts() carries taxonomy defects; they must follow incremental saves, not only full rebuilds. */
@SuppressWarnings( { "unchecked", "rawtypes" } )
class IncrementalTaxonomyConflictsTest {

    private static Page page( final PageManager pm, final String name, final String fm ) {
        final Page p = mock( Page.class );
        when( p.getName() ).thenReturn( name );
        when( p.getLastModified() ).thenReturn( new java.util.Date( 1700000000000L ) );
        when( pm.getPureText( p ) ).thenReturn( "---\n" + fm + "\n---\nbody" );
        when( pm.getPage( name ) ).thenReturn( p );
        return p;
    }

    private static boolean hasHeadless( final DefaultStructuralIndexService svc ) {
        return svc.conflicts().stream().anyMatch( c -> c.kind() == StructuralConflict.Kind.HEADLESS_CLUSTER );
    }

    @Test
    void saving_the_missing_hub_clears_the_headless_cluster_conflict() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final Page member = page( pm, "VanMember", "canonical_id: 01H8G3Z1K6Q5W7P9X2V4R0T8M1\ntype: article\ncluster: van-life" );
        when( pm.getAllPages() ).thenReturn( (Collection) List.of( member ) );
        final DefaultStructuralIndexService svc = new DefaultStructuralIndexService( pm, mock( PageCanonicalIdsDao.class ) );
        svc.rebuild();
        assertTrue( hasHeadless( svc ), "precondition: van-life has no hub" );

        page( pm, "VanLifeHub", "canonical_id: 01H8G3Z1K6Q5W7P9X2V4R0T8H1\ntype: hub\ncluster: van-life" );
        svc.onPageSaved( "VanLifeHub" );

        assertFalse( hasHeadless( svc ), "the hub now exists; conflicts(): " + svc.conflicts() );
    }

    @Test
    void saving_a_member_of_an_unheaded_cluster_reports_it() throws Exception {
        final PageManager pm = mock( PageManager.class );
        when( pm.getAllPages() ).thenReturn( (Collection) List.of() );
        final DefaultStructuralIndexService svc = new DefaultStructuralIndexService( pm, mock( PageCanonicalIdsDao.class ) );
        svc.rebuild();

        page( pm, "VanMember", "canonical_id: 01H8G3Z1K6Q5W7P9X2V4R0T8M1\ntype: article\ncluster: van-life" );
        svc.onPageSaved( "VanMember" );

        assertTrue( hasHeadless( svc ), "a member of a hub-less cluster was saved; conflicts(): " + svc.conflicts() );
    }

    /** Two live pages authored with one canonical_id: saving the second must not make the first vanish from the index. */
    @Test
    void saving_a_page_that_shares_a_live_pages_canonical_id_does_not_drop_the_first() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final String id = "01H8G3Z1K6Q5W7P9X2V4R0T8M1";
        final Page a = page( pm, "PageA", "canonical_id: " + id + "\ntype: article\ncluster: c1" );
        when( pm.getAllPages() ).thenReturn( (Collection) List.of( a ) );
        when( pm.pageExists( "PageA" ) ).thenReturn( true );
        final DefaultStructuralIndexService svc = new DefaultStructuralIndexService( pm, mock( PageCanonicalIdsDao.class ) );
        svc.rebuild();

        page( pm, "PageB", "canonical_id: " + id + "\ntype: article\ncluster: c1" );
        when( pm.pageExists( "PageB" ) ).thenReturn( true );
        svc.onPageSaved( "PageB" );

        assertTrue( svc.resolveCanonicalIdFromSlug( "PageA" ).isPresent(), "PageA is live and must stay indexed" );
        assertTrue( svc.resolveCanonicalIdFromSlug( "PageB" ).isPresent() );
    }

    /** A rename whose old slug still looks live (stale pageExists / cached read) must not take the renamed page with it. */
    @Test
    void rename_with_a_stale_old_slug_keeps_the_new_slug_indexed() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final String id = "01H8G3Z1K6Q5W7P9X2V4R0T8M1";
        final Page old = page( pm, "OldName", "canonical_id: " + id + "\ntype: article\ncluster: c1" );
        when( pm.getAllPages() ).thenReturn( (Collection) List.of( old ) );
        final DefaultStructuralIndexService svc = new DefaultStructuralIndexService( pm, mock( PageCanonicalIdsDao.class ) );
        svc.rebuild();

        page( pm, "NewName", "canonical_id: " + id + "\ntype: article\ncluster: c1" );
        when( pm.pageExists( "OldName" ) ).thenReturn( true );   // stale: the old slug still looks live
        when( pm.pageExists( "NewName" ) ).thenReturn( true );
        svc.onPageRenamed( "OldName", "NewName" );

        assertTrue( svc.resolveCanonicalIdFromSlug( "NewName" ).isPresent(), "the renamed page must stay indexed" );
        assertTrue( svc.getByCanonicalId( id ).isPresent() );
    }
}
