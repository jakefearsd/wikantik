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
package com.wikantik;

import com.github.f4b6a3.ulid.UlidCreator;
import com.wikantik.api.agent.ForAgentProjectionService;
import com.wikantik.api.comments.TextQuoteSelector;
import com.wikantik.api.knowledge.ContextRetrievalService;
import com.wikantik.auth.AbstractJDBCDatabase;
import com.wikantik.auth.UserManager;
import com.wikantik.auth.Users;
import com.wikantik.comments.CommentStore;
import com.wikantik.comments.PageOwnerService;
import com.wikantik.comments.mentions.MentionService;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import com.wikantik.knowledge.subsystem.KnowledgeSubsystem;
import com.wikantik.persistence.subsystem.PersistenceSubsystem;
import com.wikantik.testing.LogCapture;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.mockito.Mockito;

import javax.naming.Context;
import javax.naming.InitialContext;
import javax.naming.NameAlreadyBoundException;
import javax.sql.DataSource;
import java.util.Optional;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins what {@link WikiEngine} wires when a JNDI datasource is configured: the Knowledge snapshot and the
 * {@link WikiSubsystems} stash, the audit and agent-report services, the lookups the persistence subsystem resolves
 * lazily against the other snapshots (page author, login existence, login for a users.uid), the post-boot
 * {@code patchContextRetrievalService} seam with its set-once refusal, and the Knowledge snapshot rebuild on a
 * manager swap. One engine boot serves every test; the methods run in order because the retrieval install is
 * set-once.
 */
@RequiresPostgres
@TestInstance( TestInstance.Lifecycle.PER_CLASS )
@TestMethodOrder( MethodOrderer.OrderAnnotation.class )
class WikiEngineDataSourceBootCharacterizationTest {

    private DataSource ds;
    private TestEngine engine;

    @BeforeAll
    void bootWithADatabase() throws Exception {
        ds = PostgresTestDb.createDataSource();
        PostgresTestDb.truncate( "comment_mentions", "comments", "comment_threads", "page_owners" );
        TestJNDIContext.initialize();
        final Context initCtx = new InitialContext();
        try {
            initCtx.bind( "java:comp/env", new TestJNDIContext() );
        } catch ( final NameAlreadyBoundException e ) {
            org.apache.logging.log4j.LogManager.getLogger( WikiEngineDataSourceBootCharacterizationTest.class )
                    .debug( "java:comp/env already bound: {}", e.getMessage() );
        }
        final Context ctx = ( Context ) initCtx.lookup( "java:comp/env" );
        try {
            ctx.bind( AbstractJDBCDatabase.DEFAULT_DATASOURCE, ds );
        } catch ( final NameAlreadyBoundException e ) {
            ctx.rebind( AbstractJDBCDatabase.DEFAULT_DATASOURCE, ds );
        }
        final Properties props = TestEngine.getTestProperties();
        props.setProperty( com.wikantik.auth.AuthenticationManager.PROP_LOGIN_THROTTLING, "false" );
        engine = new TestEngine( props );
    }

    @AfterAll
    void stopAndUnbind() throws Exception {
        try {
            if ( engine != null ) {
                engine.deleteQuietly( "WeDsBootOwned" );
                engine.stop();
            }
        } finally {
            PostgresTestDb.truncate( "comment_mentions", "comments", "comment_threads", "page_owners" );
            // A later engine test in this JVM would otherwise find the datasource and wire subsystems it does not expect.
            TestJNDIContext.reset();
        }
    }

    @Test
    @Order( 1 )
    void theDatasourceBootBuildsEverySnapshotAndStashesTheBundle() {
        final KnowledgeSubsystem.Services knowledge = engine.getKnowledgeSubsystem();
        final PersistenceSubsystem.Services persistence = engine.getPersistenceSubsystem();
        assertNotNull( knowledge, "knowledge snapshot" );
        assertNotNull( persistence, "persistence snapshot" );
        assertSame( persistence.pageCanonicalIds(), engine.pageCanonicalIdsDao() );

        // The post-construction refresh carries the services wired after the Knowledge factory returned.
        assertSame( engine.getManager( ForAgentProjectionService.class ), knowledge.forAgentProjectionService() );
        assertNotNull( knowledge.forAgentProjectionService() );

        final WikiSubsystems stash = ( WikiSubsystems ) engine.getServletContext()
            .getAttribute( WikiSubsystems.SERVLET_CONTEXT_ATTRIBUTE );
        assertNotNull( stash, "the bundle is stashed on the servlet context" );
        assertSame( engine.getCoreSubsystem(), stash.core() );
        assertSame( persistence, stash.persistence() );
        assertSame( engine.getAuthSubsystem(), stash.auth() );
        assertSame( engine.getPageSubsystem(), stash.page() );
        assertSame( engine.getRenderingSubsystem(), stash.rendering() );
        assertSame( engine.getSearchSubsystem(), stash.search() );
        assertSame( knowledge, stash.knowledge() );
        assertSame( engine.getPageGraphSubsystem(), stash.pageGraph() );

        assertNotNull( engine.getAuditService(), "audit is wired with a datasource" );
        assertNotNull( engine.getAuditReadPolicy() );
        assertNotNull( engine.agentReportService(), "agent reports are wired with a datasource" );
        assertNotNull( engine.queryLogService() );
        assertNotNull( engine.queryLogReader() );
        assertNotNull( engine.briefingLogService() );
        assertNotNull( engine.getContentDateService() );
    }

    @Test
    @Order( 2 )
    void pageOwnershipBootstrapsFromTheFrontmatterAuthorWhenThatLoginExists() throws Exception {
        assertNotNull( engine.getManager( UserManager.class ).getUserDatabase().findByLoginName( Users.JANNE ),
            "precondition: janne is a member" );
        final String cid = UlidCreator.getUlid().toString();
        engine.saveTextAsJanne( "WeDsBootOwned", "---\ncanonical_id: " + cid + "\ntitle: WeDsBootOwned\n---\n"
            + "Body of a page whose owner comes from its author.\n" );
        assertEquals( Optional.of( "WeDsBootOwned" ),
            engine.getPageGraphSubsystem().structuralIndexService().resolveSlugFromCanonicalId( cid ),
            "precondition: indexed" );

        final PageOwnerService owners = engine.getPersistenceSubsystem().pageOwners();
        owners.deleteForPage( cid );
        assertEquals( Users.JANNE, owners.getOwner( cid ), "author janne exists, so janne owns the page" );
    }

    @Test
    @Order( 3 )
    void anUnknownCanonicalIdOrAMissingLoginGivesNoAuthorOwner() {
        final PageOwnerService owners = engine.getPersistenceSubsystem().pageOwners();
        final String unknown = UlidCreator.getUlid().toString();
        final String owner = owners.getOwner( unknown );
        assertNotEquals( Users.JANNE, owner );
        assertTrue( owners.findRaw( unknown ).isPresent(), "the bootstrap row is written" );
        assertEquals( owners.findRaw( unknown ).orElseThrow().ownerLogin(), defaultOwnerIfMember(),
            "no author: the configured default owner when that login is a member, else nobody" );
    }

    /** The default page owner the persistence subsystem was configured with, if that login is a member. */
    private String defaultOwnerIfMember() {
        final String configured = engine.getWikiProperties().getProperty( "wikantik.page_ownership.default_owner",
            "agents" );
        try {
            engine.getManager( UserManager.class ).getUserDatabase().findByLoginName( configured );
            return configured;
        } catch ( final Exception e ) {
            return null;
        }
    }

    @Test
    @Order( 4 )
    void mentionsResolveLegacyLoginsAndUserIdTokensThroughTheEngine() throws Exception {
        final PersistenceSubsystem.Services persistence = engine.getPersistenceSubsystem();
        final CommentStore comments = persistence.comments();
        final MentionService mentions = persistence.mentions();
        final String fredUid = engine.getManager( UserManager.class ).getUserDatabase()
            .findByLoginName( Users.FRED ).getUid();
        assertNotNull( fredUid, "precondition: fred has a uid" );
        final int janneBefore = mentions.unreadCount( Users.JANNE );
        final int fredBefore = mentions.unreadCount( Users.FRED );

        comments.createThread( UlidCreator.getUlid().toString(), new TextQuoteSelector( "prose", null, null ),
            Users.ADMIN, "Hello @" + Users.JANNE + " and @[Fred](user:" + fredUid + ") and @nosuchmember "
                + "and @[Ghost](user:no-such-uid)", mentions, Optional.empty() );

        assertEquals( janneBefore + 1, mentions.unreadCount( Users.JANNE ), "legacy @login of a member" );
        assertEquals( fredBefore + 1, mentions.unreadCount( Users.FRED ), "uid token of a member" );
        assertEquals( 0, mentions.unreadCount( "nosuchmember" ), "not a member: no mention" );
    }

    @Test
    @Order( 5 )
    void theRetrievalPatchInstallsOnceAndRefusesASecondCall() {
        final KnowledgeSubsystem.Services knowledge = engine.getKnowledgeSubsystem();
        final ContextRetrievalService first = Mockito.mock( ContextRetrievalService.class );
        engine.patchContextRetrievalService( first );
        final KnowledgeSubsystem.RetrievalServices installed = knowledge.retrieval().get();
        assertNotNull( installed, "the trio is installed" );
        assertSame( first, installed.contextRetrievalService() );
        assertNotNull( installed.bundleAssemblyService() );
        assertNotNull( installed.briefingAssemblyService() );

        final WikiSubsystems stash = ( WikiSubsystems ) engine.getServletContext()
            .getAttribute( WikiSubsystems.SERVLET_CONTEXT_ATTRIBUTE );
        assertSame( installed, stash.knowledge().retrieval().get(), "the stash sees the same holder" );

        try ( LogCapture log = new LogCapture( WikiEngine.class, Level.WARN ) ) {
            engine.patchContextRetrievalService( Mockito.mock( ContextRetrievalService.class ) );
            assertSame( installed, knowledge.retrieval().get(), "the first install is kept" );
            assertTrue( log.events().stream().anyMatch( e -> e.getMessage().getFormattedMessage().equals(
                "patchContextRetrievalService called more than once; keeping the originally installed retrieval services" ) ) );
        }
    }

    @Test
    @Order( 6 )
    void swappingAKnowledgeServiceAfterBootRebuildsTheKnowledgeSnapshot() {
        final KnowledgeSubsystem.Services before = engine.getKnowledgeSubsystem();
        final ForAgentProjectionService replacement = Mockito.mock( ForAgentProjectionService.class );
        engine.setManager( ForAgentProjectionService.class, replacement );
        final KnowledgeSubsystem.Services after = engine.getKnowledgeSubsystem();
        assertNotSame( before, after );
        assertSame( replacement, after.forAgentProjectionService() );
    }
}
