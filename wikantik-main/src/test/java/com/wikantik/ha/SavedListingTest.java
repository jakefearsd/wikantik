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
package com.wikantik.ha;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SavedListingTest {

    private static PageListingSnapshot listing( final int version ) {
        return new PageListingSnapshot( Map.of( "A", new PageListingSnapshot.Entry( version, 1L ) ) );
    }

    @Test
    void withoutAFileNothingIsEnabledOrSaved() {
        final SavedListing s = new SavedListing( null, null );
        assertFalse( s.enabled() );
        assertNull( s.lastSaved() );
        assertNull( s.capture( null ) );
        s.offerPending( listing( 1 ), false, false );
        s.savePending( false, false );
    }

    @Test
    void pendingListingIsSavedOnlyWhenIdleAndNothingOwed( @TempDir final Path dir ) {
        final Path file = dir.resolve( "listing.json" );
        final AtomicBoolean idle = new AtomicBoolean( false );
        final SavedListing s = new SavedListing( file, idle::get );
        s.offerPending( listing( 1 ), false, false );

        s.savePending( false, false );
        assertFalse( Files.exists( file ), "queues busy" );
        idle.set( true );
        s.savePending( false, true );
        assertFalse( Files.exists( file ), "work owed" );
        s.savePending( true, false );
        assertFalse( Files.exists( file ), "stopping" );
        s.savePending( false, false );
        assertTrue( Files.exists( file ) );
        assertEquals( listing( 1 ), s.lastSaved() );
        assertEquals( listing( 1 ), new SavedListing( file, null ).lastSaved(), "read back at boot" );
    }

    @Test
    void offerIsIgnoredWhileOwedOrStopping( @TempDir final Path dir ) {
        final Path file = dir.resolve( "listing.json" );
        final SavedListing s = new SavedListing( file, null );
        s.offerPending( listing( 1 ), false, true );
        s.offerPending( listing( 1 ), true, false );
        s.savePending( false, false );
        assertFalse( Files.exists( file ) );
    }

    @Test
    void saveWhenIdleRefusesWhileQueuesStayBusy( @TempDir final Path dir ) {
        final Path file = dir.resolve( "listing.json" );
        final SavedListing busy = new SavedListing( file, () -> false );
        busy.saveWhenIdle( listing( 2 ), Duration.ofMillis( 300 ) );
        assertFalse( Files.exists( file ) );

        final SavedListing idle = new SavedListing( file, () -> true );
        idle.saveWhenIdle( listing( 2 ), Duration.ofSeconds( 2 ) );
        assertEquals( listing( 2 ), idle.lastSaved() );
    }
}
