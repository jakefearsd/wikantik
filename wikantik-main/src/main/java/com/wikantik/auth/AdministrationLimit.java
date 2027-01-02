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

import com.wikantik.WikiSession;
import com.wikantik.api.core.Session;
import com.wikantik.auth.permissions.AdminPermission;
import com.wikantik.auth.permissions.AllPermission;
import com.wikantik.auth.permissions.GroupPermission;

import java.security.Permission;
import java.security.Principal;
import java.time.Clock;
import java.time.Instant;

/**
 * Until when a session may use the rights of an administrator. The person keeps everything else they may do. A session
 * without one is not limited.
 */
public final class AdministrationLimit {

    private final Clock clock;
    private volatile Instant endsAt;

    private AdministrationLimit( final Instant endsAt, final Clock clock ) {
        this.endsAt = endsAt;
        this.clock = clock;
    }

    /** The group and the role whose members administer. */
    private static final String ADMINISTRATORS = "Admin";

    /** True for the role or group of the administrators. */
    public static boolean isAdministrators( final Principal principal ) {
        return AuthenticationManager.isRolePrincipal( principal ) && ADMINISTRATORS.equals( principal.getName() );
    }

    /** True for what only an administrator may do: everything, an area of the administration, and saying who administers. */
    static boolean isAdministration( final Permission permission ) {
        return permission instanceof AllPermission || permission instanceof AdminPermission
                || permission instanceof GroupPermission group && ADMINISTRATORS.equals( group.getGroup() );
    }

    /** As long as the session lasts. */
    public static AdministrationLimit none() {
        return until( Instant.MAX, Clock.systemUTC() );
    }

    /** Not at all. */
    public static AdministrationLimit withheld() {
        return new AdministrationLimit( Instant.MIN, Clock.systemUTC() );
    }

    /** Up to that moment. */
    public static AdministrationLimit until( final Instant moment, final Clock clock ) {
        return new AdministrationLimit( moment, clock );
    }

    /** True when {@code principal} is the administrators' and a session with this limit may not use it. */
    public boolean withholds( final Principal principal ) {
        return isAdministrators( principal ) && isOver();
    }

    /** Puts the limit on {@code session}, in place of an earlier one. Only the wiki's own sessions carry one. */
    void applyTo( final Session session ) {
        if( session instanceof WikiSession limited ) {
            limited.limitAdministration( this );
        }
    }

    public boolean isOver() {
        return !clock.instant().isBefore( endsAt );
    }

    public Instant endsAt() {
        return endsAt;
    }

    /** Ends it now, in every session that holds it. */
    public void end() {
        endsAt = Instant.MIN;
    }
}
