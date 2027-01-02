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
package com.wikantik.derived;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wikantik.api.connectors.CredentialStore;
import com.wikantik.api.connectors.DriveAuthCoordinator;
import com.wikantik.api.connectors.SourceConnector;
import com.wikantik.api.connectors.SyncBatch;
import com.wikantik.api.connectors.SyncCursor;
import com.wikantik.api.connectors.SyncStateStore;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.connectors.SyncOrchestrator;
import com.wikantik.connectors.config.ConnectorConfigCodec;
import com.wikantik.connectors.config.ConnectorConfigRow;
import com.wikantik.connectors.config.JdbcConnectorConfigStore;
import com.wikantik.connectors.gdrive.DriveConfig;
import com.wikantik.connectors.runtime.ConnectorRegistry;
import com.wikantik.connectors.runtime.ConnectorRuntime;
import com.wikantik.connectors.runtime.ConnectorStatusReader;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

@RequiresPostgres
class ConnectorConfigServiceTest {

    private JdbcConnectorConfigStore configStore;
    private FakeSyncStateStore syncState;
    private FakeCredentialStore credStore;
    private ConnectorRuntime runtime;
    private List< String > pageDeletes;
    private List< String > orphanStamps;
    private List< DriveAuthCoordinator > installedCoordinators;
    private List< String > runHistoryPurges;
    private Properties props;

    @BeforeEach void schema() throws Exception {
        final DataSource ds = PostgresTestDb.createDataSource();
        PostgresTestDb.truncate( "connector_configs" );
        configStore = new JdbcConnectorConfigStore( ds );
        syncState = new FakeSyncStateStore();
        credStore = new FakeCredentialStore();
        pageDeletes = new ArrayList<>();
        orphanStamps = new ArrayList<>();
        installedCoordinators = new ArrayList<>();
        runHistoryPurges = new ArrayList<>();
        props = new Properties();

        final SyncOrchestrator orch = mock( SyncOrchestrator.class );
        final ConnectorRegistry emptyRegistry = new ConnectorRegistry( Map.of(), Map.of() );
        runtime = new ConnectorRuntime( emptyRegistry, orch, new ConnectorStatusReader( mock( DataSource.class ) ) );
    }

    private ConnectorConfigService service( final Map< String, SourceConnector > propertiesConnectors,
            final Map< String, String > propertiesTypes, final Map< String, DriveConfig > propertiesDriveConfigs ) {
        final DerivedPageIngestionService.PageDeleter pageDeleter = pageDeletes::add;
        final Consumer< String > orphanStamper = orphanStamps::add;
        final Consumer< DriveAuthCoordinator > coordinatorInstaller = installedCoordinators::add;
        final Consumer< String > runHistoryPurger = runHistoryPurges::add;
        return new ConnectorConfigService( configStore, syncState, credStore, runtime,
            new ConnectorConfigService.PropertiesOrigin( propertiesConnectors, propertiesTypes, propertiesDriveConfigs ),
            new ConnectorConfigService.Seams( pageDeleter, orphanStamper, coordinatorInstaller, runHistoryPurger ),
            props );
    }

    private static SourceConnector stubConnector( final String id ) {
        return new SourceConnector() {
            @Override public String connectorId() { return id; }
            @Override public SyncBatch poll( final SyncCursor c ) {
                return new SyncBatch( List.of(), List.of(), new SyncCursor( "done" ), true );
            }
        };
    }

    private static JsonObject json( final String raw ) {
        return JsonParser.parseString( raw ).getAsJsonObject();
    }

    // ---- create ------------------------------------------------------------------------------

    @Test void createValidRowAppearsInRegistryAndList() {
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        final JsonObject cfg = json( "{\"repo\":\"jake/notes\"}" );
        final ConnectorConfigCodec.Validation v = svc.create( "gh", "github", cfg, true, 24, "Eng", "notes,gh", "Gh-" );
        assertTrue( v.ok(), "expected no validation errors: " + v.errors() );

        assertTrue( runtime.registry().get( "gh" ).isPresent() );
        assertEquals( "db", runtime.registry().originOf( "gh" ) );

        final Optional< ConnectorConfigService.ConnectorView > view = svc.get( "gh" );
        assertTrue( view.isPresent() );
        assertEquals( "db", view.get().origin() );
        assertTrue( view.get().secretsSet().isEmpty() );
        assertTrue( svc.list().stream().anyMatch( vw -> vw.id().equals( "gh" ) ) );
    }

    @Test void createRejectsDuplicateOfPropertiesId() {
        final ConnectorConfigService svc = service(
            Map.of( "legacy", stubConnector( "legacy" ) ), Map.of( "legacy", "feed" ), Map.of() );
        final JsonObject cfg = json( "{\"feed_urls\":[\"https://example.com/feed.xml\"]}" );
        final ConnectorConfigCodec.Validation v = svc.create( "legacy", "feed", cfg, true, 0, null, null, null );
        assertFalse( v.ok() );
        assertTrue( v.errors().containsKey( "connector_id" ), v.errors().toString() );
        assertTrue( configStore.get( "legacy" ).isEmpty(), "nothing should be persisted" );
    }

    @Test void createRejectsBadConfig() {
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        final JsonObject cfg = json( "{}" );   // github requires "repo"
        final ConnectorConfigCodec.Validation v = svc.create( "gh2", "github", cfg, true, 0, null, null, null );
        assertFalse( v.ok() );
        assertTrue( v.errors().containsKey( "repo" ), v.errors().toString() );
        assertTrue( configStore.get( "gh2" ).isEmpty() );
        assertTrue( runtime.registry().get( "gh2" ).isEmpty() );
    }

    @Test void createRejectsUnknownType() {
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        final ConnectorConfigCodec.Validation v1 = svc.create( "fs1", "filesystem", json( "{}" ), true, 0, null, null, null );
        assertFalse( v1.ok() );
        assertTrue( v1.errors().containsKey( "connector_type" ) );

        final ConnectorConfigCodec.Validation v2 = svc.create( "fs2", null, json( "{}" ), true, 0, null, null, null );
        assertFalse( v2.ok() );
        assertTrue( v2.errors().containsKey( "connector_type" ) );
    }

    @Test void createRejectsSecretKeysInConfig() {
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        final JsonObject cfg = json( "{\"repo\":\"jake/notes\",\"token\":\"ghp_x\"}" );

        final ConnectorConfigCodec.Validation v = svc.create( "gh6", "github", cfg, true, 0, null, null, null );

        assertFalse( v.ok() );
        assertTrue( v.errors().containsKey( "token" ), v.errors().toString() );
        assertEquals( "secret values must be stored via the credentials endpoint, not config", v.errors().get( "token" ) );
        assertTrue( configStore.get( "gh6" ).isEmpty(), "nothing should be persisted" );
        assertTrue( runtime.registry().get( "gh6" ).isEmpty() );
    }

    // ---- update ------------------------------------------------------------------------------

    @Test void updatePropertiesOriginThrows() {
        final ConnectorConfigService svc = service(
            Map.of( "legacy", stubConnector( "legacy" ) ), Map.of( "legacy", "feed" ), Map.of() );
        final JsonObject cfg = json( "{\"feed_urls\":[\"https://example.com/feed.xml\"]}" );
        assertThrows( ConnectorConfigService.PropertiesOriginException.class,
            () -> svc.update( "legacy", cfg, true, 0, null, null, null ) );
    }

    @Test void updateRejectsSecretKeysInConfig() {
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        svc.create( "gh7", "github", json( "{\"repo\":\"jake/notes\"}" ), true, 0, null, null, null );
        final String before = configStore.get( "gh7" ).orElseThrow().configJson();

        final JsonObject cfg = json( "{\"repo\":\"jake/notes\",\"client_secret\":\"shh\"}" );
        final ConnectorConfigCodec.Validation v = svc.update( "gh7", cfg, true, 0, null, null, null );

        assertFalse( v.ok() );
        assertTrue( v.errors().containsKey( "client_secret" ), v.errors().toString() );
        assertEquals( "secret values must be stored via the credentials endpoint, not config", v.errors().get( "client_secret" ) );
        assertEquals( before, configStore.get( "gh7" ).orElseThrow().configJson(), "row must be unchanged" );
    }

    // ---- credential/endpoint binding ---------------------------------------------------------

    private static final String CONF_ACME =
        "{\"base_url\":\"https://acme.atlassian.net\",\"space_key\":\"ENG\",\"email\":\"a@b.c\"}";

    @Test void updateRefusesEndpointHostChangeWhileCredentialsExist() {
        // The stored api_token is sent as HTTP Basic to whatever host base_url names, so
        // repointing the host at an attacker-controlled server exfiltrates the secret.
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        svc.create( "conf1", "confluence", json( CONF_ACME ), true, 0, null, null, null );
        credStore.put( "conf1", "api_token", "shh-real-token" );
        final String before = configStore.get( "conf1" ).orElseThrow().configJson();

        final ConnectorConfigCodec.Validation v = svc.update( "conf1",
            json( "{\"base_url\":\"https://evil.example.com\",\"space_key\":\"ENG\",\"email\":\"a@b.c\"}" ),
            true, 0, null, null, null );

        assertFalse( v.ok() );
        assertTrue( v.errors().containsKey( "base_url" ), v.errors().toString() );
        assertEquals( before, configStore.get( "conf1" ).orElseThrow().configJson(), "row must be unchanged" );
    }

    @Test void updateAllowsNonHostChangesWhileCredentialsExist() {
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        svc.create( "conf2", "confluence", json( CONF_ACME ), true, 0, null, null, null );
        credStore.put( "conf2", "api_token", "shh-real-token" );

        final ConnectorConfigCodec.Validation v = svc.update( "conf2",
            json( "{\"base_url\":\"https://acme.atlassian.net\",\"space_key\":\"OPS\",\"email\":\"a@b.c\"}" ),
            true, 0, null, null, null );

        assertTrue( v.ok(), v.errors().toString() );
        assertTrue( configStore.get( "conf2" ).orElseThrow().configJson().contains( "OPS" ) );
    }

    @Test void updateAllowsHostChangeWhenNoCredentialsAreStored() {
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        svc.create( "conf3", "confluence", json( CONF_ACME ), true, 0, null, null, null );

        final ConnectorConfigCodec.Validation v = svc.update( "conf3",
            json( "{\"base_url\":\"https://other.atlassian.net\",\"space_key\":\"ENG\",\"email\":\"a@b.c\"}" ),
            true, 0, null, null, null );

        assertTrue( v.ok(), v.errors().toString() );
        assertTrue( configStore.get( "conf3" ).orElseThrow().configJson().contains( "other.atlassian.net" ) );
    }

    private ConnectorConfigCodec.Validation updateBaseUrl( final String id, final String newBaseUrl,
            final boolean withCredentials ) {
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        svc.create( id, "confluence", json( CONF_ACME ), true, 0, null, null, null );
        if ( withCredentials ) {
            credStore.put( id, "api_token", "shh-real-token" );
        }
        return svc.update( id,
            json( "{\"base_url\":\"" + newBaseUrl + "\",\"space_key\":\"ENG\",\"email\":\"a@b.c\"}" ),
            true, 0, null, null, null );
    }

    @Test void updateRefusesSchemeChangeWhileCredentialsExist() {
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        final String inside = "{\"base_url\":\"%s://confluence.lan\",\"space_key\":\"ENG\",\"email\":\"a@b.c\"}";
        svc.create( "conf4", "confluence", json( inside.formatted( "https" ) ), true, 0, null, null, null );
        credStore.put( "conf4", "api_token", "shh-real-token" );
        final ConnectorConfigCodec.Validation v = svc.update( "conf4", json( inside.formatted( "http" ) ), true, 0, null, null, null );
        assertFalse( v.ok() );
        assertTrue( v.errors().containsKey( "base_url" ), v.errors().toString() );
    }

    @Test void updateRefusesPortChangeWhileCredentialsExist() {
        final ConnectorConfigCodec.Validation v = updateBaseUrl( "conf5", "https://acme.atlassian.net:8443", true );
        assertFalse( v.ok() );
        assertTrue( v.errors().containsKey( "base_url" ), v.errors().toString() );
    }

    @Test void updateAllowsExplicitDefaultPortWhileCredentialsExist() {
        final ConnectorConfigCodec.Validation v = updateBaseUrl( "conf6", "https://acme.atlassian.net:443", true );
        assertTrue( v.ok(), v.errors().toString() );
    }

    @Test void updateAllowsSchemeAndPortChangeWhenNoCredentialsAreStored() {
        final ConnectorConfigCodec.Validation v = updateBaseUrl( "conf7", "http://confluence.lan:8080", false );
        assertTrue( v.ok(), v.errors().toString() );
    }

    // ---- enabled/disabled ------------------------------------------------------------------------

    @Test void disabledRowIsListedButNotRegistered() {
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        final JsonObject cfg = json( "{\"feed_urls\":[\"https://example.com/feed.xml\"]}" );
        final ConnectorConfigCodec.Validation v = svc.create( "f1", "feed", cfg, false, 0, null, null, null );
        assertTrue( v.ok(), v.errors().toString() );

        assertTrue( svc.list().stream().anyMatch( vw -> vw.id().equals( "f1" ) ) );
        assertTrue( runtime.registry().get( "f1" ).isEmpty() );
    }

    // ---- delete ------------------------------------------------------------------------------

    @Test void deleteKeepStampsOrphansAndPurges() {
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        final JsonObject cfg = json( "{\"repo\":\"jake/notes\"}" );
        svc.create( "gh3", "github", cfg, true, 0, null, null, null );
        credStore.put( "gh3", "token", "secret-value" );
        syncState.seed( "gh3", "Page1", "Page2" );

        final ConnectorConfigService.DeleteResult result = svc.delete( "gh3", false );

        assertEquals( new ConnectorConfigService.DeleteResult( 2, 0, 1, List.of() ), result );
        assertEquals( List.of(), pageDeletes );
        assertEquals( List.of( "Page1", "Page2" ), orphanStamps );
        assertTrue( configStore.get( "gh3" ).isEmpty() );
        assertTrue( runtime.registry().get( "gh3" ).isEmpty() );
        assertTrue( syncState.purged.contains( "gh3" ) );
        assertTrue( credStore.list( "gh3" ).isEmpty() );
    }

    @Test void deleteCascadeDeletesPages() {
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        final JsonObject cfg = json( "{\"repo\":\"jake/notes\"}" );
        svc.create( "gh4", "github", cfg, true, 0, null, null, null );
        syncState.seed( "gh4", "Page1", "Page2" );

        final ConnectorConfigService.DeleteResult result = svc.delete( "gh4", true );

        assertEquals( new ConnectorConfigService.DeleteResult( 0, 2, 0, List.of() ), result );
        assertEquals( List.of( "Page1", "Page2" ), pageDeletes );
        assertEquals( List.of(), orphanStamps );
        assertTrue( configStore.get( "gh4" ).isEmpty() );
    }

    @Test void deleteCascadeReportsAPageWhoseDeleteFailedAsKeptAndCarriesOn() {
        final ConnectorConfigService svc = new ConnectorConfigService( configStore, syncState, credStore, runtime,
            new ConnectorConfigService.PropertiesOrigin( Map.of(), Map.of(), Map.of() ),
            new ConnectorConfigService.Seams( name -> {
                if ( name.equals( "Page1" ) ) throw new ProviderException( "disk full" );
                if ( name.equals( "Page2" ) ) throw new IllegalStateException();
                pageDeletes.add( name );
            }, orphanStamps::add, installedCoordinators::add, runHistoryPurges::add ),
            props );
        svc.create( "gh10", "github", json( "{\"repo\":\"jake/notes\"}" ), true, 0, null, null, null );
        syncState.seed( "gh10", "Page1", "Page2", "Page3" );

        final ConnectorConfigService.DeleteResult result = svc.delete( "gh10", true );

        assertEquals( 1, result.pagesDeleted() );
        assertEquals( 2, result.pagesKept() );
        assertEquals( List.of( new ConnectorConfigService.KeptPage( "Page1", "disk full" ),
            new ConnectorConfigService.KeptPage( "Page2", "IllegalStateException" ) ), result.keptPages() );
        assertEquals( List.of( "Page3" ), pageDeletes );
        assertEquals( List.of( "Page1", "Page2" ), orphanStamps, "a kept page is stamped as for a removal without pages" );
        assertTrue( configStore.get( "gh10" ).isEmpty() );
        assertTrue( syncState.items( "gh10" ).isEmpty() );
    }

    @Test void deleteAlsoPurgesRunHistory() {
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        final JsonObject cfg = json( "{\"repo\":\"jake/notes\"}" );
        svc.create( "gh5", "github", cfg, true, 0, null, null, null );

        svc.delete( "gh5", false );

        assertEquals( List.of( "gh5" ), runHistoryPurges,
            "delete must purge the connector's run history exactly once" );
    }

    @Test void deletePropertiesOriginThrows() {
        final ConnectorConfigService svc = service(
            Map.of( "legacy", stubConnector( "legacy" ) ), Map.of( "legacy", "feed" ), Map.of() );
        assertThrows( ConnectorConfigService.PropertiesOriginException.class,
            () -> svc.delete( "legacy", false ) );
    }

    // ---- import ------------------------------------------------------------------------------

    @Test void importPersistsPropertiesConnector() {
        final ConnectorConfigService svc = service(
            Map.of( "legacy", stubConnector( "legacy" ) ), Map.of( "legacy", "feed" ), Map.of() );
        final JsonObject cfg = json( "{\"feed_urls\":[\"https://example.com/feed.xml\"]}" );

        final ConnectorConfigCodec.Validation v = svc.importFromProperties( "legacy", cfg );

        assertTrue( v.ok(), v.errors().toString() );
        assertTrue( configStore.get( "legacy" ).isPresent() );
        assertEquals( "db", runtime.registry().originOf( "legacy" ) );
    }

    @Test void importRejectsNonPropertiesId() {
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        final ConnectorConfigCodec.Validation v = svc.importFromProperties( "nope", json( "{}" ) );
        assertFalse( v.ok() );
        assertTrue( v.errors().containsKey( "connector_id" ) );
    }

    @Test void importRejectsAlreadyImported() {
        final ConnectorConfigService svc = service(
            Map.of( "legacy", stubConnector( "legacy" ) ), Map.of( "legacy", "feed" ), Map.of() );
        final JsonObject cfg = json( "{\"feed_urls\":[\"https://example.com/feed.xml\"]}" );
        svc.importFromProperties( "legacy", cfg );

        final ConnectorConfigCodec.Validation v2 = svc.importFromProperties( "legacy", cfg );
        assertFalse( v2.ok() );
        assertTrue( v2.errors().containsKey( "connector_id" ) );
    }

    // ---- gdrive redirect default + coordinator rebuild ----------------------------------------

    @Test void gdriveCreateDefaultsRedirectUri() {
        props.setProperty( "wikantik.baseURL", "https://w.example" );
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        final JsonObject cfg = json( "{\"folder_ids\":[\"f1\"],\"client_id\":\"cid\"}" );

        final ConnectorConfigCodec.Validation v = svc.create( "gd1", "gdrive", cfg, true, 0, null, null, null );

        assertTrue( v.ok(), v.errors().toString() );
        final String stored = configStore.get( "gd1" ).orElseThrow().configJson();
        assertTrue( stored.contains( "https://w.example/admin/connector-oauth/gdrive/callback" ), stored );
        assertEquals( 1, installedCoordinators.size() );
        assertNotNull( installedCoordinators.get( 0 ) );
    }

    // ---- rebuild resilience ---------------------------------------------------------------------

    @Test void badDbRowIsSkippedNotFatal() {
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        // A valid connector first.
        svc.create( "good1", "feed", json( "{\"feed_urls\":[\"https://example.com/feed.xml\"]}" ), true, 0, null, null, null );
        // Hand-insert an invalid row directly (bypasses create()'s validation).
        configStore.upsert( new ConnectorConfigRow( "bad-gh", "github", true, 0, "{}", null, null, null ) );

        svc.rebuild();

        assertTrue( runtime.registry().get( "good1" ).isPresent(), "good connector must survive a bad sibling row" );
        assertTrue( runtime.registry().get( "bad-gh" ).isEmpty(), "invalid row must not produce a registry entry" );
    }

    // ---- PropertiesOriginException -----------------------------------------------------------

    @Test void propertiesOriginExceptionCarriesConnectorId() {
        final ConnectorConfigService.PropertiesOriginException e =
            new ConnectorConfigService.PropertiesOriginException( "legacy" );
        assertEquals( "legacy", e.connectorId() );
    }

    // ---- list/get over the properties origin --------------------------------------------------

    @Test void listIncludesUnshadowedPropertiesOriginConnector() {
        final ConnectorConfigService svc = service(
            Map.of( "legacy", stubConnector( "legacy" ) ), Map.of( "legacy", "feed" ), Map.of() );

        final List< ConnectorConfigService.ConnectorView > list = svc.list();

        assertTrue( list.stream().anyMatch( v -> v.id().equals( "legacy" ) && v.origin().equals( "properties" )
                && v.type().equals( "feed" ) ), list.toString() );
    }

    @Test void getReturnsPropertiesViewForUnshadowedPropertiesOriginId() {
        final ConnectorConfigService svc = service(
            Map.of( "legacy", stubConnector( "legacy" ) ), Map.of( "legacy", "feed" ), Map.of() );

        final Optional< ConnectorConfigService.ConnectorView > v = svc.get( "legacy" );

        assertTrue( v.isPresent() );
        assertEquals( "properties", v.get().origin() );
        assertEquals( "feed", v.get().type() );
    }

    @Test void getReturnsEmptyForCompletelyUnknownId() {
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        assertTrue( svc.get( "nope" ).isEmpty() );
    }

    // ---- update/delete against a truly unknown id ---------------------------------------------

    @Test void updateUnknownIdThrowsIllegalArgument() {
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        assertThrows( IllegalArgumentException.class,
            () -> svc.update( "nope", json( "{}" ), true, 0, null, null, null ) );
    }

    @Test void deleteUnknownIdThrowsIllegalArgument() {
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        assertThrows( IllegalArgumentException.class, () -> svc.delete( "nope", false ) );
    }

    // ---- delete tolerates a failing run-history purge ------------------------------------------

    @Test void deleteCompletesWhenRunHistoryPurgeThrows() {
        final ConnectorConfigService svc = new ConnectorConfigService( configStore, syncState, credStore, runtime,
            new ConnectorConfigService.PropertiesOrigin( Map.of(), Map.of(), Map.of() ),
            new ConnectorConfigService.Seams( pageDeletes::add, orphanStamps::add, installedCoordinators::add,
                id -> { throw new RuntimeException( "purge backend down" ); } ),
            props );
        svc.create( "gh9", "github", json( "{\"repo\":\"jake/notes\"}" ), true, 0, null, null, null );

        final ConnectorConfigService.DeleteResult result = svc.delete( "gh9", false );

        assertNotNull( result );
        assertTrue( configStore.get( "gh9" ).isEmpty(), "delete must still complete despite the purge failure" );
    }

    // ---- defaultsFor / intervalHoursFor ---------------------------------------------------------

    @Test void defaultsForReturnsStoredContentDefaultsWhenRowExists() {
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        svc.create( "gh10", "github", json( "{\"repo\":\"jake/notes\"}" ), true, 0, "Eng", "a, b", "Gh-" );

        final ConnectorConfigService.ContentDefaults d = svc.defaultsFor( "gh10" );

        assertEquals( "Eng", d.cluster() );
        assertEquals( List.of( "a", "b" ), d.tags() );
        assertEquals( "Gh-", d.pagePrefix() );
    }

    @Test void defaultsForReturnsEmptyWhenRowMissing() {
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        assertEquals( ConnectorConfigService.ContentDefaults.EMPTY, svc.defaultsFor( "nope" ) );
    }

    @Test void intervalHoursForReturnsStoredValueWhenRowExists() {
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        svc.create( "gh11", "github", json( "{\"repo\":\"jake/notes\"}" ), true, 12, null, null, null );
        assertEquals( 12L, svc.intervalHoursFor( "gh11" ) );
    }

    @Test void intervalHoursForFallsBackToGlobalDefaultWhenRowMissing() {
        props.setProperty( "wikantik.connectors.sync.interval.hours", "6" );
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        assertEquals( 6L, svc.intervalHoursFor( "nope" ) );
    }

    @Test void globalIntervalDefaultFallsBackToZeroOnUnparsableProperty() {
        props.setProperty( "wikantik.connectors.sync.interval.hours", "not-a-number" );
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        assertEquals( 0L, svc.intervalHoursFor( "nope" ) );
    }

    // ---- dbView tolerates a corrupted stored config -------------------------------------------

    @Test void getShowsEmptyConfigWhenStoredJsonIsCorrupted() {
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        configStore.upsert( new ConnectorConfigRow( "bad-json", "github", true, 0, "{not valid json", null, null, null ) );

        final Optional< ConnectorConfigService.ConnectorView > v = svc.get( "bad-json" );

        assertTrue( v.isPresent() );
        assertEquals( new JsonObject(), v.get().config() );
    }

    // ---- isAbsent() tolerates a non-string redirect_uri ----------------------------------------

    @Test void gdriveCreatePreservesAnExplicitNonBlankRedirectUri() {
        props.setProperty( "wikantik.baseURL", "https://w.example" );
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        final JsonObject cfg = json(
            "{\"folder_ids\":[\"f1\"],\"client_id\":\"cid\",\"redirect_uri\":\"https://custom.example/cb\"}" );

        final ConnectorConfigCodec.Validation v = svc.create( "gd3", "gdrive", cfg, true, 0, null, null, null );

        assertTrue( v.ok(), v.errors().toString() );
        final String stored = configStore.get( "gd3" ).orElseThrow().configJson();
        assertTrue( stored.contains( "https://custom.example/cb" ), stored );
        assertFalse( stored.contains( "w.example/admin/connector-oauth" ), stored );
    }

    @Test void gdriveCreateTreatsBlankStringRedirectUriAsAbsentAndDefaultsIt() {
        props.setProperty( "wikantik.baseURL", "https://w.example" );
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        final JsonObject cfg = json(
            "{\"folder_ids\":[\"f1\"],\"client_id\":\"cid\",\"redirect_uri\":\"   \"}" );

        final ConnectorConfigCodec.Validation v = svc.create( "gd4", "gdrive", cfg, true, 0, null, null, null );

        assertTrue( v.ok(), v.errors().toString() );
        final String stored = configStore.get( "gd4" ).orElseThrow().configJson();
        assertTrue( stored.contains( "https://w.example/admin/connector-oauth/gdrive/callback" ), stored );
    }

    @Test void gdriveCreateTreatsNonStringRedirectUriAsAbsentAndDefaultsIt() {
        props.setProperty( "wikantik.baseURL", "https://w.example" );
        final ConnectorConfigService svc = service( Map.of(), Map.of(), Map.of() );
        final JsonObject cfg = json( "{\"folder_ids\":[\"f1\"],\"client_id\":\"cid\",\"redirect_uri\":[1,2]}" );

        final ConnectorConfigCodec.Validation v = svc.create( "gd2", "gdrive", cfg, true, 0, null, null, null );

        assertTrue( v.ok(), v.errors().toString() );
        final String stored = configStore.get( "gd2" ).orElseThrow().configJson();
        assertTrue( stored.contains( "https://w.example/admin/connector-oauth/gdrive/callback" ), stored );
    }

    // ---- fakes -------------------------------------------------------------------------------

    private static final class FakeCredentialStore implements CredentialStore {
        private final Map< String, Map< String, String > > data = new LinkedHashMap<>();

        @Override public boolean enabled() { return true; }

        @Override public void put( final String connectorId, final String name, final String secret ) {
            data.computeIfAbsent( connectorId, k -> new LinkedHashMap<>() ).put( name, secret );
        }

        @Override public Optional< String > get( final String connectorId, final String name ) {
            return Optional.ofNullable( data.getOrDefault( connectorId, Map.of() ).get( name ) );
        }

        @Override public List< String > list( final String connectorId ) {
            return new ArrayList<>( data.getOrDefault( connectorId, Map.of() ).keySet() );
        }

        @Override public void delete( final String connectorId, final String name ) {
            final Map< String, String > m = data.get( connectorId );
            if ( m != null ) m.remove( name );
        }
    }

    private static final class FakeSyncStateStore implements SyncStateStore {
        private final Map< String, List< SyncedItem > > byConnector = new LinkedHashMap<>();
        private final List< String > purged = new ArrayList<>();

        void seed( final String connectorId, final String... pageNames ) {
            final List< SyncedItem > items = new ArrayList<>();
            for ( final String page : pageNames ) items.add( new SyncedItem( "uri:" + page, page, Instant.now() ) );
            byConnector.put( connectorId, items );
        }

        @Override public Optional< SyncCursor > loadCursor( final String connectorId ) { return Optional.empty(); }
        @Override public void saveCursor( final String connectorId, final SyncCursor cursor ) { }
        @Override public Optional< String > syncedHash( final String connectorId, final String sourceUri ) { return Optional.empty(); }
        @Override public void recordSynced( final String connectorId, final String sourceUri, final String contentHash,
                final String pageName, final List< String > aclRefs ) { }
        @Override public Optional< String > pageNameFor( final String connectorId, final String sourceUri ) { return Optional.empty(); }
        @Override public List< String > knownUris( final String connectorId ) { return List.of(); }
        @Override public void removeSynced( final String connectorId, final String sourceUri ) { }

        @Override public void purge( final String connectorId ) {
            purged.add( connectorId );
            byConnector.remove( connectorId );
        }

        @Override public List< SyncedItem > items( final String connectorId ) {
            return byConnector.getOrDefault( connectorId, List.of() );
        }
    }
}
