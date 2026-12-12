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
package com.wikantik.providers;

import com.wikantik.TestEngine;
import com.wikantik.api.core.Page;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.providers.PageProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Collectors;

/** Version numbering, history and move behaviour of the real {@link VersioningFileProvider} (found by a PIT pass, BH-C2). */
class VersioningFileProviderIntegrityTest {

    private final TestEngine engine = TestEngine.build( TestEngine.getTestProperties( "/wikantik-vers-custom.properties" ) );
    private final PageProvider provider = realProvider();

    private PageProvider realProvider() {
        final PageProvider p = engine.getManager( PageManager.class ).getProvider();
        return p instanceof CachingProvider ? ( ( CachingProvider ) p ).getRealProvider() : p;
    }

    @AfterEach
    void tearDown() {
        engine.stop();
    }

    private static List< Integer > versions( final List< Page > history ) {
        return history.stream().map( Page::getVersion ).collect( Collectors.toList() );
    }

    @Test
    void aVersionBelowOneOrAboveTheLatestDoesNotExist() throws Exception {
        engine.saveText( "Vp", "v1" );
        engine.saveText( "Vp", "v2" );
        engine.saveText( "Vp", "v3" );

        Assertions.assertThrows( NoSuchVersionException.class, () -> provider.getPageText( "Vp", 0 ) );
        Assertions.assertThrows( NoSuchVersionException.class, () -> provider.getPageText( "Vp", 4 ) );
        Assertions.assertTrue( provider.getPageText( "Vp", 3 ).startsWith( "v3" ) );
        Assertions.assertTrue( provider.getPageText( "Vp", 1 ).startsWith( "v1" ) );
    }

    @Test
    void aSinglySavedPageIsVersionOneInInfoAndHistory() throws Exception {
        engine.saveText( "Single", "only" );

        Assertions.assertEquals( 1, provider.getPageInfo( "Single", PageProvider.LATEST_VERSION ).getVersion() );
        Assertions.assertEquals( List.of( 1 ), versions( provider.getVersionHistory( "Single" ) ) );
        Assertions.assertThrows( NoSuchVersionException.class, () -> provider.getPageText( "Single", 2 ) );
    }

    @Test
    void aMovedPageTakesItsWholeHistoryAndLeavesNoneBehindForTheNextPageOfTheOldName() throws Exception {
        engine.saveText( "Old", "one" );
        engine.saveText( "Old", "two" );
        engine.saveText( "Old", "three" );
        // read the target first, so any cached properties for the new name are those of a page that did not exist
        Assertions.assertTrue( provider.getVersionHistory( "New" ).isEmpty() );
        Assertions.assertNull( provider.getPageInfo( "New", PageProvider.LATEST_VERSION ) );

        provider.movePage( "Old", "New" );

        Assertions.assertEquals( List.of( 3, 2, 1 ), versions( provider.getVersionHistory( "New" ) ) );
        Assertions.assertEquals( 3, provider.getPageInfo( "New", PageProvider.LATEST_VERSION ).getVersion() );
        Assertions.assertTrue( provider.getPageText( "New", 1 ).startsWith( "one" ) );
        Assertions.assertTrue( provider.getPageText( "New", 2 ).startsWith( "two" ) );
        Assertions.assertTrue( provider.getVersionHistory( "Old" ).isEmpty() );

        engine.saveText( "Old", "fresh" );
        Assertions.assertEquals( List.of( 1 ), versions( provider.getVersionHistory( "Old" ) ) );
        engine.saveText( "New", "four" );
        Assertions.assertEquals( List.of( 4, 3, 2, 1 ), versions( provider.getVersionHistory( "New" ) ) );
    }

    @Test
    void deletingTheLatestVersionLetsTheNextSaveReuseItsNumber() throws Exception {
        engine.saveText( "Dv", "one" );
        engine.saveText( "Dv", "two" );
        Assertions.assertEquals( 2, provider.getPageInfo( "Dv", PageProvider.LATEST_VERSION ).getVersion() );

        provider.deleteVersion( "Dv", PageProvider.LATEST_VERSION );

        Assertions.assertEquals( List.of( 1 ), versions( provider.getVersionHistory( "Dv" ) ) );
        Assertions.assertTrue( provider.getPageText( "Dv", PageProvider.LATEST_VERSION ).startsWith( "one" ) );
        engine.saveText( "Dv", "again" );
        Assertions.assertEquals( List.of( 2, 1 ), versions( provider.getVersionHistory( "Dv" ) ) );
        Assertions.assertTrue( provider.getPageText( "Dv", 2 ).startsWith( "again" ) );
    }

    @Test
    void deletingTheOnlyVersionRemovesThePage() throws Exception {
        engine.saveText( "Lone", "x" );

        provider.deleteVersion( "Lone", 1 );

        Assertions.assertFalse( provider.pageExists( "Lone" ) );
        Assertions.assertTrue( provider.getVersionHistory( "Lone" ).isEmpty() );
    }
}
