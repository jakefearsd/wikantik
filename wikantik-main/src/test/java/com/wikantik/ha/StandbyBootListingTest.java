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

import com.wikantik.BootStepInjectingTestEngine;
import com.wikantik.TestEngine;
import com.wikantik.TestJNDIContext;
import com.wikantik.api.managers.ReferenceManager;
import com.wikantik.jdbc.testing.RequiresPostgres;
import com.wikantik.runtime.boot.BootStep;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * A page the active container writes while a standby boots, after the standby's page provider has started but
 * before its first catch-up, is caught by that first catch-up: the provider lists the store as it starts, and the
 * catch-up diffs against that listing. The page is written by a boot step that runs after the reference manager's
 * start-up scan, and the directory watcher is off, so only the catch-up can link it.
 */
@RequiresPostgres
class StandbyBootListingTest {

    @Test
    void aPageWrittenDuringBootIsCaughtByTheFirstCatchUp() throws Exception {
        final DataSource ds = StandbyCatchUpTest.bindDatabase();
        StandbyCatchUpTest.holdLeaseElsewhere( ds );
        final Path root = Path.of( "target", "standby-boot-listing-" + System.nanoTime() );
        final Path pages = root.resolve( "pages" );
        Files.createDirectories( pages );
        TestEngine engine = null;
        try {
            engine = BootStepInjectingTestEngine.build( StandbyCatchUpTest.standbyProps( root, "boot-listing-under-test" ),
                    "structural-spine", BootStep.abortRestOnFailure( "test-page-written-during-boot", env ->
                            Files.writeString( pages.resolve( "WrittenDuringBoot.md" ), "---\ncanonical_id: "
                                    + "01JBOOTLISTING000000000000\ntype: article\nsummary: Written while the standby "
                                    + "booted\n---\n# Written during boot\n\nSee [BootListingTarget](BootListingTarget).\n",
                                    StandardCharsets.UTF_8 ) ) );
            assertSame( HaRole.STANDBY, HaRuntime.current().role(), "the engine must boot as a standby" );
            final ReferenceManager references = engine.getManager( ReferenceManager.class );

            Awaitility.await( "the first catch-up links the page written during boot" )
                    .atMost( 60, TimeUnit.SECONDS )
                    .until( () -> references.findReferrers( "BootListingTarget" ).contains( "WrittenDuringBoot" ) );
        } finally {
            if ( engine != null ) {
                engine.stop();
            }
            StandbyCatchUpTest.awaitBootThreads();
            HaRuntime.resetForTests();   // the standby's shutdown leaves writing closed for good
            StandbyCatchUpTest.releaseLease( ds );
            TestJNDIContext.reset();
        }
    }
}
