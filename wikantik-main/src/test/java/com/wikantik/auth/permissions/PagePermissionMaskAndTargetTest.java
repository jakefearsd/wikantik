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
package com.wikantik.auth.permissions;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Characterizes {@link PagePermission}'s action-mask parsing, mask implication and wildcard target matching through
 * its package-private static entry points (which {@link GroupPermission}, {@link WikiPermission},
 * {@link AllPermission} and {@link AdminPermission} also call).
 */
class PagePermissionMaskAndTargetTest {

    @Test
    void everyActionMapsToItsOwnBitCaseInsensitively() {
        assertEquals( PagePermission.VIEW_MASK, PagePermission.createMask( "VIEW" ) );
        assertEquals( PagePermission.EDIT_MASK, PagePermission.createMask( "Edit" ) );
        assertEquals( PagePermission.COMMENT_MASK, PagePermission.createMask( "comment" ) );
        assertEquals( PagePermission.MODIFY_MASK, PagePermission.createMask( "modify" ) );
        assertEquals( PagePermission.UPLOAD_MASK, PagePermission.createMask( "upload" ) );
        assertEquals( PagePermission.DELETE_MASK, PagePermission.createMask( "delete" ) );
        assertEquals( PagePermission.RENAME_MASK, PagePermission.createMask( "rename" ) );
        assertEquals( 0x7f, PagePermission.createMask( "view,edit,comment,modify,upload,delete,rename" ) );
        assertEquals( PagePermission.VIEW_MASK, PagePermission.createMask( "view,view" ) );
    }

    @Test
    void blankNullOrUnknownActionsAreRejected() {
        assertEquals( "Actions cannot be blank or null",
                assertThrows( IllegalArgumentException.class, () -> PagePermission.createMask( null ) ).getMessage() );
        assertEquals( "Actions cannot be blank or null",
                assertThrows( IllegalArgumentException.class, () -> PagePermission.createMask( "" ) ).getMessage() );
        assertEquals( "Unrecognized action: fly",
                assertThrows( IllegalArgumentException.class, () -> PagePermission.createMask( "view,fly" ) ).getMessage() );
        assertThrows( IllegalArgumentException.class, () -> new PagePermission( "w:P", "teleport" ) );
    }

    @Test
    void impliedMaskChainsThroughEveryStep() {
        assertEquals( 0, PagePermission.impliedMask( 0 ) );
        assertEquals( PagePermission.VIEW_MASK, PagePermission.impliedMask( PagePermission.VIEW_MASK ) );
        // delete -> modify -> edit+upload -> comment -> view
        assertEquals( 0x5f, PagePermission.impliedMask( PagePermission.DELETE_MASK ) );
        // rename -> edit -> comment -> view
        assertEquals( 0x27, PagePermission.impliedMask( PagePermission.RENAME_MASK ) );
        assertEquals( 0x4f, PagePermission.impliedMask( PagePermission.MODIFY_MASK ) );
        assertEquals( 0x9, PagePermission.impliedMask( PagePermission.UPLOAD_MASK ) );
        assertEquals( 0x7f, PagePermission.impliedMask( 0x7f ) );
    }

    @Test
    void targetSubsetMatching() {
        assertFalse( PagePermission.isSubset( null, "a" ) );
        assertFalse( PagePermission.isSubset( "a", null ) );
        assertFalse( PagePermission.isSubset( null, null ) );
        assertTrue( PagePermission.isSubset( "Main", "Main" ) );
        assertTrue( PagePermission.isSubset( "*", "Anything" ) );
        assertTrue( PagePermission.isSubset( "*", "*" ) );
        assertTrue( PagePermission.isSubset( "*Page", "MainPage" ) );
        assertFalse( PagePermission.isSubset( "*Page", "PageMain" ) );
        assertTrue( PagePermission.isSubset( "Main*", "MainPage" ) );
        assertFalse( PagePermission.isSubset( "Main*", "TheMain" ) );
        assertFalse( PagePermission.isSubset( "Main", "MainPage" ) );
        assertFalse( PagePermission.isSubset( "Ma*in", "MaXin" ) );
        assertTrue( PagePermission.isSubset( "Main*", "Main" ) );
    }

    @Test
    void impliesCombinesMaskWikiAndPage() {
        final PagePermission all = new PagePermission( "*:*", "delete" );
        assertTrue( all.implies( new PagePermission( "w:Page", "view,edit,upload,comment,modify" ) ) );
        assertFalse( all.implies( new PagePermission( "w:Page", "rename" ) ) );
        assertFalse( new PagePermission( "w:Main*", "view" ).implies( new PagePermission( "x:MainPage", "view" ) ) );
        assertFalse( new PagePermission( "w:Main*", "view" ).implies( new PagePermission( "Page", "view" ) ) );
        assertFalse( new PagePermission( "w:Main", "view" ).implies( new AllPermission( "w" ) ) );
    }

    @Test
    void constructorNormalizesActionsAndStripsAttachments() {
        final PagePermission p = new PagePermission( "w:Main/file.png", "Edit,VIEW,comment" );
        assertEquals( "comment,edit,view", p.getActions() );
        assertEquals( "Main", p.getPage() );
        assertEquals( "w", p.getWiki() );
        assertEquals( "(\"com.wikantik.auth.permissions.PagePermission\",\"w:Main\",\"comment,edit,view\")", p.toString() );
        final PagePermission noWiki = new PagePermission( ":Main", "view" );
        assertEquals( null, noWiki.getWiki() );
        assertEquals( "(\"com.wikantik.auth.permissions.PagePermission\",\":Main\",\"view\")", noWiki.toString() );
    }
}
