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

/**
 * What {@code /api/health/ready} answers in lease mode: 200 only on the active container, and not once a planned
 * handover has withdrawn readiness ({@link RoleMachine#withdrawReadiness()}: the drain's readiness grace, stage E
 * item 7). The write guard is deliberately not consulted: an active container fenced past its lease deadline (the
 * database unreachable for more than the deadline) stays ready and keeps serving reads from the page store, while its
 * guard refuses writes. A frozen active that resumes is kept out by the proxy's {@code health_passes 2} and exits on
 * its overdue renew (stage E round 3).
 *
 * @param ready 200 when true, else 503
 * @param role  the label it reports: active, standby, promoting, or draining (leaving, its readiness grace included)
 */
public record Readiness( boolean ready, String role ) {

    /** The readiness of the container {@code machine} runs. */
    public static Readiness of( final RoleMachine machine ) {
        final HaRole role = machine.role();
        if ( role == HaRole.ACTIVE && !machine.leaving() ) {
            return new Readiness( true, "active" );
        }
        return new Readiness( false, switch ( role ) {
            case STANDBY -> "standby";
            case PROMOTING -> "promoting";
            case ACTIVE, DRAINING, EXITING -> "draining";
        } );
    }
}
