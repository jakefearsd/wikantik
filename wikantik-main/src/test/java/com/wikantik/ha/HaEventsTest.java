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

import com.wikantik.testing.LogCapture;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HaEventsTest {

    @Test
    void promotedCarriesItsFields() {
        try ( LogCapture cap = new LogCapture( HaEvents.LOGGER_NAME, Level.INFO ) ) {
            HaEvents.promoted( "blue-1a2b3c4d", 7, TakeoverKind.UNPLANNED, 1_234_567L );
            final List< LogEvent > got = cap.events();
            assertEquals( 1, got.size() );
            final Map< String, String > f = got.get( 0 ).getContextData().toMap();
            assertEquals( "ha.promoted", f.get( "event.action" ) );
            assertEquals( "blue-1a2b3c4d", f.get( "ha.holder" ) );
            assertEquals( "7", f.get( "ha.epoch" ) );
            assertEquals( "unplanned", f.get( "ha.takeover_kind" ) );
            assertEquals( "1234567", f.get( "event.duration" ) );
        }
    }

    @Test
    void everyEventCarriesItsActionAndFields() {
        try ( LogCapture cap = new LogCapture( HaEvents.LOGGER_NAME, Level.INFO ) ) {
            HaEvents.deadlinePassed( "h", 1 );
            HaEvents.leaseLost( "h", 2 );
            HaEvents.steppedDown( "h", 3, "sigterm" );
            HaEvents.failoverSuppressed( "h", 4, "hold_window" );
            HaEvents.staleWrite( "h", 5, "SomePage", 12, 4 );
            final List< Map< String, String > > f = cap.events().stream()
                    .map( e -> e.getContextData().toMap() ).toList();
            assertEquals( List.of( "ha.deadline_passed", "ha.lease_lost", "ha.stepped_down",
                    "ha.failover_suppressed", "ha.stale_write" ), f.stream().map( m -> m.get( "event.action" ) ).toList() );
            assertEquals( List.of( "1", "2", "3", "4", "5" ), f.stream().map( m -> m.get( "ha.epoch" ) ).toList() );
            assertTrue( f.stream().allMatch( m -> "h".equals( m.get( "ha.holder" ) ) ) );
            assertEquals( "sigterm", f.get( 2 ).get( "ha.reason" ) );
            assertEquals( "hold_window", f.get( 3 ).get( "ha.reason" ) );
            assertEquals( "SomePage", f.get( 4 ).get( "ha.page" ) );
            assertEquals( "12", f.get( 4 ).get( "ha.version" ) );
            assertEquals( "4", f.get( 4 ).get( "ha.version_epoch" ) );
        }
    }
}
