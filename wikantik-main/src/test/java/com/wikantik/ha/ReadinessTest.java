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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ReadinessTest {

    private static Readiness of( final HaRole role, final boolean open, final boolean leaving ) {
        final RoleMachine m = mock( RoleMachine.class );
        when( m.role() ).thenReturn( role );
        when( m.isOpen() ).thenReturn( open );
        when( m.leaving() ).thenReturn( leaving );
        return Readiness.of( m );
    }

    @Test
    void anActiveContainerNotLeavingIsReadyWhateverItsWriteGuard() {
        assertEquals( new Readiness( true, "active" ), of( HaRole.ACTIVE, true, false ) );
        // fenced past its lease deadline (database unreachable): still ready, so reads go on; the guard refuses writes
        assertEquals( new Readiness( true, "active" ), of( HaRole.ACTIVE, false, false ) );
        assertEquals( new Readiness( false, "draining" ), of( HaRole.ACTIVE, true, true ) );
        assertEquals( new Readiness( false, "draining" ), of( HaRole.ACTIVE, false, true ) );
    }

    @Test
    void everyOtherRoleIsUnreadyWithItsLabel() {
        assertEquals( new Readiness( false, "standby" ), of( HaRole.STANDBY, false, false ) );
        assertEquals( new Readiness( false, "promoting" ), of( HaRole.PROMOTING, true, false ) );
        assertEquals( new Readiness( false, "draining" ), of( HaRole.DRAINING, true, true ) );
        assertEquals( new Readiness( false, "draining" ), of( HaRole.EXITING, false, false ) );
    }
}
