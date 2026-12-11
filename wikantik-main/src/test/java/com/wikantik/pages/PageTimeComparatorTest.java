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

import com.wikantik.TestEngine;
import com.wikantik.api.core.Page;
import com.wikantik.api.spi.Wiki;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Date;


/**
 * Unit tests corresponding to {@link PageTimeComparator}.
 */
public class PageTimeComparatorTest {

    TestEngine engine = TestEngine.build();
    PageTimeComparator comparator = new PageTimeComparator();
    Page p1 = Wiki.contents().page( engine, "A" );
    Page p2 = Wiki.contents().page( engine, "B" );
    Page p3 = Wiki.contents().page( engine, "A" );

    @Test
    void shouldCheckCompareByTimeGetsMoreRecentOnTop() {
        p1.setLastModified( new Date( 0L ) );
        p2.setLastModified( new Date( 1L ) );

        Assertions.assertEquals( 1, comparator.compare( p1, p2 ) );
        Assertions.assertEquals( -1, comparator.compare( p2, p1 ) );
    }

    @Test
    void shouldCheckCompareByEqualsTimeUsesPageName() {
        p1.setLastModified( new Date( 0L ) );
        p2.setLastModified( new Date( 0L ) );

        Assertions.assertEquals( -1, comparator.compare( p1, p2 ) );
    }

    @Test
    void shouldCheckCompareByEqualsTimeAndNameUsesPageVersion() {
        p1.setLastModified( new Date( 0L ) );
        p3.setLastModified( new Date( 0L ) );
        p1.setVersion( 1 );
        p3.setVersion( 2 );

        Assertions.assertEquals( -1, comparator.compare( p1, p3 ) );

        p3.setVersion( 1 );
        Assertions.assertEquals( 0, comparator.compare( p1, p3 ) );
    }

    @Test
    void nullDatesOrderConsistentlyAndTransitively() {
        final java.util.Random rnd = new java.util.Random( 42L );
        final java.util.List< Page > pages = new java.util.ArrayList<>();
        for( int i = 0; i < 200; i++ ) {
            final Page p = Wiki.contents().page( engine, "P" + i );
            if( rnd.nextInt( 3 ) > 0 ) {
                p.setLastModified( new Date( rnd.nextInt( 20 ) ) );
            }
            pages.add( p );
        }
        // direct transitivity: a<b and b<c must imply a<c
        for( final Page a : pages ) {
            for( final Page b : pages ) {
                if( comparator.compare( a, b ) >= 0 ) {
                    continue;
                }
                for( final Page c : pages ) {
                    if( comparator.compare( b, c ) < 0 ) {
                        Assertions.assertTrue( comparator.compare( a, c ) < 0, "not transitive" );
                    }
                }
            }
        }
        Assertions.assertDoesNotThrow( () -> java.util.Collections.sort( pages, comparator ) );
    }

}
