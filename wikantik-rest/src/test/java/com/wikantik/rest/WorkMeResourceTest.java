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
package com.wikantik.rest;

import com.google.gson.JsonObject;
import com.wikantik.work.WorkRole;
import com.wikantik.work.WorkService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;

import static com.wikantik.rest.WorkHttp.ALICE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

class WorkMeResourceTest {

    private WorkService svc;
    private WorkMeResource servlet;
    private com.wikantik.work.WorkNotificationsService notifications;
    private com.wikantik.work.WorkIntakeService intake;

    @BeforeEach
    void setUp() throws Exception {
        svc = Mockito.mock( WorkService.class );
        Mockito.when( svc.deployments() ).thenReturn( Mockito.mock( com.wikantik.work.WorkDeploymentsService.class ) );
        final com.wikantik.work.WorkFeatures features = Mockito.mock( com.wikantik.work.WorkFeatures.class );
        notifications = Mockito.mock( com.wikantik.work.WorkNotificationsService.class );
        Mockito.when( svc.features() ).thenReturn( features );
        Mockito.when( features.notifications() ).thenReturn( notifications );
        intake = Mockito.mock( com.wikantik.work.WorkIntakeService.class );
        Mockito.when( features.intake() ).thenReturn( intake );
        Mockito.when( notifications.preference( ALICE ) ).thenReturn(
            new com.wikantik.work.NotifyPreference( com.wikantik.work.EmailMode.OFF, false, false ) );
        servlet = WorkHttp.wire( new WorkMeResource(), svc, ALICE );
    }

    @Test
    void meCarriesTheNotifyFlags() throws Exception {
        Mockito.when( notifications.preference( ALICE ) ).thenReturn(
            new com.wikantik.work.NotifyPreference( com.wikantik.work.EmailMode.DAILY, true, false ) );
        final JsonObject n = get().json().getAsJsonObject().getAsJsonObject( "notify" );
        assertTrue( n.get( "emailAvailable" ).getAsBoolean() );
        assertFalse( n.get( "webhooksAvailable" ).getAsBoolean() );
        assertEquals( 2, n.size(), "the caller's email choice is on notify-prefs, not here" );
    }

    private WorkHttp.Result get() throws Exception {
        return WorkHttp.call( servlet, "GET", "/api/work/me", null, Map.of(), null );
    }

    @Test
    void returnsWaitingOnItemsAndProjectsWithRole() throws Exception {
        Mockito.when( svc.waitingOn( ALICE ) ).thenReturn( List.of( new com.wikantik.work.WaitingItem( WorkHttp.item( "PLAT-1", "alice", 1 ), "assigned", null ) ) );
        Mockito.when( svc.listProjectsWithRoles( ALICE ) ).thenReturn( List.of(
            new WorkService.ProjectRole( WorkHttp.project( "PLAT" ), WorkRole.LEAD ) ) );
        final JsonObject o = get().json().getAsJsonObject();
        assertEquals( "PLAT-1", o.getAsJsonArray( "waitingOn" ).get( 0 ).getAsJsonObject().get( "key" ).getAsString() );
        assertEquals( "lead", o.getAsJsonArray( "projects" ).get( 0 ).getAsJsonObject().get( "role" ).getAsString() );
    }

    @Test
    void aMergeOutsidePolicyWaitsWithItsOwnReason() throws Exception {
        Mockito.when( svc.waitingOn( ALICE ) ).thenReturn( List.of( new com.wikantik.work.WaitingItem(
            WorkHttp.item( "PLAT-1", "alice", 1 ), com.wikantik.work.WaitingItem.CHANGE_OUTSIDE_POLICY, null ) ) );
        final JsonObject item = get().json().getAsJsonObject().getAsJsonArray( "waitingOn" ).get( 0 ).getAsJsonObject();
        assertEquals( "change_outside_policy", item.getAsJsonObject( "waiting" ).get( "reason" ).getAsString() );
    }

    @Test
    void responseShowsDisplayNameNotLogin() throws Exception {
        Mockito.when( svc.waitingOn( ALICE ) ).thenReturn( List.of( new com.wikantik.work.WaitingItem( WorkHttp.item( "PLAT-1", "alice", 1 ), "assigned", null ) ) );
        final JsonObject item = get().json().getAsJsonObject().getAsJsonArray( "waitingOn" ).get( 0 ).getAsJsonObject();
        assertEquals( "Name of alice", item.get( "assigneeName" ).getAsString() );
        assertEquals( "Name of alice", item.get( "assignee" ).getAsString(), "not even your own login" );
    }

    private static com.wikantik.work.WorkEvent handoff( final String actor, final com.wikantik.work.Actor.Kind kind,
                                                        final Long agentId ) {
        return new com.wikantik.work.WorkEvent( 9, 1, 7L, "PLAT-1", java.time.Instant.parse( "2026-11-15T09:00:00Z" ), actor,
            kind, agentId, "handoff", "in_progress|", "review|alice", "please review the migration" );
    }

    @Test
    void waitingOnCarriesHandoffByNameAndNote() throws Exception {
        Mockito.when( svc.waitingOn( ALICE ) ).thenReturn( List.of( new com.wikantik.work.WaitingItem(
            WorkHttp.item( "PLAT-1", "alice", 1 ), "assigned", handoff( "carol", com.wikantik.work.Actor.Kind.HUMAN, null ) ) ) );
        final JsonObject w = get().json().getAsJsonObject().getAsJsonArray( "waitingOn" ).get( 0 ).getAsJsonObject()
            .getAsJsonObject( "waiting" );
        assertEquals( "assigned", w.get( "reason" ).getAsString() );
        assertEquals( "Name of carol", w.get( "byName" ).getAsString() );
        assertEquals( "human", w.get( "byKind" ).getAsString() );
        assertEquals( "please review the migration", w.get( "note" ).getAsString() );
        assertEquals( "2026-11-15T09:00:00Z", w.get( "at" ).getAsString() );
        assertFalse( w.has( "by" ), "a login is for admins only" );
    }

    @Test
    void anAdminAlsoGetsTheLoginInBy() throws Exception {
        final com.wikantik.work.Actor admin = com.wikantik.work.Actor.human( "root", java.util.Set.of(), true );
        servlet = WorkHttp.wire( new WorkMeResource(), svc, admin );
        Mockito.when( notifications.preference( admin ) ).thenReturn(
            new com.wikantik.work.NotifyPreference( com.wikantik.work.EmailMode.OFF, false, false ) );
        Mockito.when( svc.waitingOn( admin ) ).thenReturn( List.of( new com.wikantik.work.WaitingItem(
            WorkHttp.item( "PLAT-1", "root", 1 ), "assigned", handoff( "carol", com.wikantik.work.Actor.Kind.HUMAN, null ) ) ) );
        Mockito.when( svc.listProjectsWithRoles( admin ) ).thenReturn( List.of() );
        final JsonObject w = get().json().getAsJsonObject().getAsJsonArray( "waitingOn" ).get( 0 ).getAsJsonObject()
            .getAsJsonObject( "waiting" );
        assertEquals( "carol", w.get( "by" ).getAsString() );
        assertEquals( "Name of carol", w.get( "byName" ).getAsString() );
    }

    @Test
    void anAgentHandoffIsByTheAgentsCurrentName() throws Exception {
        final com.wikantik.work.WorkRegistryService registry = Mockito.mock( com.wikantik.work.WorkRegistryService.class );
        Mockito.when( svc.registry() ).thenReturn( registry );
        Mockito.when( registry.listAgents( ALICE ) ).thenReturn( List.of( new com.wikantik.work.Agent( 5, "builder", "", "", "alice",
            List.of(), java.time.Instant.EPOCH, null ) ) );
        Mockito.when( svc.waitingOn( ALICE ) ).thenReturn( List.of( new com.wikantik.work.WaitingItem(
            WorkHttp.item( "PLAT-1", "alice", 1 ), "assigned", handoff( "builder-old", com.wikantik.work.Actor.Kind.AGENT, 5L ) ) ) );
        final JsonObject w = get().json().getAsJsonObject().getAsJsonArray( "waitingOn" ).get( 0 ).getAsJsonObject()
            .getAsJsonObject( "waiting" );
        assertEquals( "builder", w.get( "byName" ).getAsString() );
        assertEquals( "agent", w.get( "byKind" ).getAsString() );
        assertFalse( w.has( "by" ) );
    }

    @Test
    void aMentionHasNoHandoffBehindIt() throws Exception {
        Mockito.when( svc.waitingOn( ALICE ) ).thenReturn( List.of( new com.wikantik.work.WaitingItem(
            WorkHttp.item( "PLAT-1", "bob", 1 ), "mentioned", null ) ) );
        final JsonObject w = get().json().getAsJsonObject().getAsJsonArray( "waitingOn" ).get( 0 ).getAsJsonObject()
            .getAsJsonObject( "waiting" );
        assertEquals( "mentioned", w.get( "reason" ).getAsString() );
        assertTrue( w.get( "byName" ).isJsonNull() );
        assertTrue( w.get( "note" ).isJsonNull() );
    }

    @Test
    void disabledFeatureIs404() throws Exception {
        Mockito.doReturn( null ).when( servlet ).workService();
        assertEquals( 404, get().status() );
    }

    @Test
    void anonymousIs401() throws Exception {
        Mockito.doReturn( null ).when( servlet ).actor( any() );
        assertEquals( 401, get().status() );
    }

    @Test
    void unexpectedFailureIs500() throws Exception {
        Mockito.when( svc.waitingOn( any() ) ).thenThrow( new java.sql.SQLException( "boom" ) );
        final WorkHttp.Result r = get();
        assertEquals( 500, r.status() );
        assertFalse( r.body().contains( "boom" ) );
    }

    @Test
    void anArchivedProjectSaysSo() throws Exception {
        Mockito.when( svc.waitingOn( any() ) ).thenReturn( List.of() );
        final com.wikantik.work.Project p = WorkHttp.project( "OLD" );
        final com.wikantik.work.Project archived = new com.wikantik.work.Project( p.id(), p.key(), p.name(),
            p.description(), p.defaultAutonomy(), p.createdAt(), java.time.Instant.parse( "2026-11-10T00:00:00Z" ), null );
        Mockito.when( svc.listProjectsWithRoles( ALICE ) ).thenReturn( List.of(
            new WorkService.ProjectRole( archived, WorkRole.MEMBER ),
            new WorkService.ProjectRole( WorkHttp.project( "NEW" ), WorkRole.MEMBER ) ) );
        final var projects = get().json().getAsJsonObject().getAsJsonArray( "projects" );
        assertTrue( projects.get( 0 ).getAsJsonObject().get( "archived" ).getAsBoolean() );
        assertFalse( projects.get( 1 ).getAsJsonObject().get( "archived" ).getAsBoolean() );
    }

    @Test
    void meListsReportableProjects() throws Exception {
        Mockito.when( intake.reportableProjects( ALICE ) ).thenReturn( List.of(
            new com.wikantik.work.ReportableProject( "PLAT", "Platform", WorkRole.REPORTER ),
            new com.wikantik.work.ReportableProject( "WEB", "Website", WorkRole.MEMBER ) ) );
        final com.google.gson.JsonArray r = get().json().getAsJsonObject().getAsJsonArray( "reportable" );
        assertEquals( 2, r.size() );
        final JsonObject first = r.get( 0 ).getAsJsonObject();
        assertEquals( java.util.Set.of( "key", "name", "role" ), first.keySet(), "key, name and role only" );
        assertEquals( "PLAT", first.get( "key" ).getAsString() );
        assertEquals( "Platform", first.get( "name" ).getAsString() );
        assertEquals( "reporter", first.get( "role" ).getAsString() );
        assertEquals( "member", r.get( 1 ).getAsJsonObject().get( "role" ).getAsString() );
    }

    @Test
    void aReporterOnlyCallerHasNoProjectsAndOneReportable() throws Exception {
        Mockito.when( intake.reportableProjects( ALICE ) ).thenReturn( List.of(
            new com.wikantik.work.ReportableProject( "PLAT", "Platform", WorkRole.REPORTER ) ) );
        final JsonObject o = get().json().getAsJsonObject();
        assertEquals( 0, o.getAsJsonArray( "projects" ).size() );
        assertEquals( 1, o.getAsJsonArray( "reportable" ).size() );
    }
}
