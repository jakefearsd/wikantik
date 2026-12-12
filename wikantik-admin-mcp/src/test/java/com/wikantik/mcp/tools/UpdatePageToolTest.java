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
package com.wikantik.mcp.tools;

import com.wikantik.mcp.ToolSchemas;

import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.AccessRuleShapeException;
import com.wikantik.api.exceptions.FrontmatterValidationException;
import com.wikantik.api.frontmatter.schema.FieldViolation;
import com.wikantik.api.frontmatter.schema.FrontmatterWarningSink;
import com.wikantik.api.frontmatter.schema.Severity;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.SystemPageRegistry;
import com.wikantik.api.pages.PageSaveHelper;
import com.wikantik.api.pages.SaveOptions;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class UpdatePageToolTest {

    /** A helper mock whose saveTracked delegates to saveText, so tests stub and verify the one method. */
    private static PageSaveHelper helperMock() {
        return mock( PageSaveHelper.class, inv -> {
            if ( "saveTracked".equals( inv.getMethod().getName() ) && inv.getArguments().length == 3 ) {
                final PageSaveHelper self = (PageSaveHelper) inv.getMock();
                final Page saved = self.saveText( inv.getArgument( 0 ), inv.getArgument( 1 ), inv.getArgument( 2 ) );
                return new com.wikantik.api.pages.SaveOutcome( saved, 0, false );
            }
            return org.mockito.Answers.RETURNS_DEFAULTS.answer( inv );
        } );
    }


    @Test
    void name_isUpdatePage() {
        assertEquals( "update_page",
            new UpdatePageTool( helperMock(), mock( PageManager.class ), null ).name() );
    }

    @Test
    void definition_requiresOnlySlug_hashAndContentOptional() {
        final UpdatePageTool t = new UpdatePageTool(
            helperMock(), mock( PageManager.class ), null );
        final var req = ToolSchemas.required( t.definition().inputSchema() );
        assertTrue( req.contains( "slug" ) );
        // The hash is enforced at run time (optional only for an edits-only body change), so the
        // schema must not require it or the SDK would refuse an edits call before execute().
        assertFalse( req.contains( "expectedContentHash" ) );
        // content is now OPTIONAL — a metadata-only edit must not require re-sending the body.
        assertFalse( req.contains( "content" ) );
    }

    @Test
    void execute_updatesWhenHashMatches() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 2 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( "current body" );

        final String currentHash = McpToolUtils.computeContentHash( "current body" );

        final UpdatePageTool tool = new UpdatePageTool( helper, pm, null );
        tool.setDefaultAuthor( "bot" );
        final McpSchema.CallToolResult result = tool.execute( Map.of(
            "slug", "P",
            "content", "new body",
            "expectedContentHash", currentHash ) );

        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertTrue( text.contains( "\"updated\":true" ) );
        assertTrue( text.contains( "\"newContentHash\"" ) );
        verify( helper, times( 1 ) ).saveText(
            eq( "P" ), eq( "new body" ), any( SaveOptions.class ) );
    }

    /** #104: an access rule the wiki cannot read is refused, citing its shape, line and how to write it instead. */
    @Test
    void execute_refusesAnUnreadableAccessRuleCitingTheReason() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 2 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( "current body" );
        final String currentHash = McpToolUtils.computeContentHash( "current body" );

        doThrow( new AccessRuleShapeException( List.of( new AccessRuleShapeException.Violation(
                AccessRuleShapeException.CODE, "DENY", 3, null, "[{DENY view Bob}]",
                "The access rule on line 3 ([{DENY view Bob}]) cannot be read: access rules only allow: there is no DENY "
                        + "(DENY). To restrict the page, write `[{ALLOW …}]`; to show the syntax, put it in `code`." ) ) ) )
            .when( helper ).saveText( eq( "P" ), any(), any( SaveOptions.class ) );

        final McpSchema.CallToolResult result = new UpdatePageTool( helper, pm, null ).execute( Map.of(
            "slug", "P", "content", "body\n\n[{DENY view Bob}]\n", "expectedContentHash", currentHash ) );

        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertTrue( text.contains( "\"updated\":false" ), text );
        assertTrue( text.contains( "access rule shape refused" ), text );
        assertTrue( text.contains( "\"code\":\"ACCESS_RULE_SHAPE\"" ), text );
        assertTrue( text.contains( "\"shape\":\"DENY\"" ), text );
        assertTrue( text.contains( "\"line\":3" ), text );
        assertTrue( text.contains( "put it in `code`" ), text );
    }

    private static List< AccessRuleShapeException.Violation > denyViolations( final int n ) {
        return java.util.stream.IntStream.rangeClosed( 1, n ).mapToObj( i -> new AccessRuleShapeException.Violation(
                AccessRuleShapeException.CODE, "DENY", i, null, "[{deny ", "The access rule on line " + i + " cannot be read." ) )
                .toList();
    }

    /** I1: the refusal cites the first violations and the total, however many the text holds. */
    @Test
    void execute_anAccessRuleRefusalIsBoundedAndCarriesTheTotal() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 2 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( "current body" );
        final String currentHash = McpToolUtils.computeContentHash( "current body" );
        doThrow( new AccessRuleShapeException( denyViolations( 150_000 ) ) )
            .when( helper ).saveText( eq( "P" ), any(), any( SaveOptions.class ) );

        final String text = ( (McpSchema.TextContent) new UpdatePageTool( helper, pm, null ).execute( Map.of(
            "slug", "P", "content", "[{deny ", "expectedContentHash", currentHash ) ).content().get( 0 ) ).text();

        assertTrue( text.length() < 64 * 1024, "refusal of " + text.length() + " chars" );
        assertTrue( text.contains( "\"total\":150000" ), text.substring( 0, 300 ) );
        assertFalse( text.contains( "line 51 " ), "only the first 50 violations are cited" );
    }

    /** M3: a refused write leaves no warning behind in the thread's sinks, as the sibling refusals do. */
    @Test
    void execute_anAccessRuleRefusalClearsTheWarningSinks() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 2 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( "current body" );
        final String currentHash = McpToolUtils.computeContentHash( "current body" );
        doAnswer( inv -> {
            FrontmatterWarningSink.put( "P", List.of( FieldViolation.of(
                "status", Severity.WARNING, "status.noncanonical", "non-canonical status" ) ) );
            com.wikantik.api.content.ContentWarningSink.put( List.of( new com.wikantik.api.content.ContentViolation(
                "body", com.wikantik.api.frontmatter.schema.Severity.WARNING, "C", "a math warning", null ) ) );
            throw new AccessRuleShapeException( denyViolations( 1 ) );
        } ).when( helper ).saveText( eq( "P" ), any(), any( SaveOptions.class ) );

        new UpdatePageTool( helper, pm, null ).execute( Map.of(
            "slug", "P", "content", "[{DENY view Bob}]", "expectedContentHash", currentHash ) );

        assertTrue( FrontmatterWarningSink.drain( "P" ).isEmpty(), "frontmatter warnings left in the sink" );
        assertTrue( com.wikantik.api.content.ContentWarningSink.drain().isEmpty(), "content warnings left in the sink" );
    }

    @Test
    void execute_refusesOnFrontmatterValidationErrorCitingViolations() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 2 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( "current body" );
        final String currentHash = McpToolUtils.computeContentHash( "current body" );

        doThrow( new FrontmatterValidationException( List.of( FieldViolation.of(
                "audience", Severity.ERROR, "audience.enum.invalid",
                "`audience: \"robots\"` is not allowed. Allowed values: humans, agents, both." ) ) ) )
            .when( helper ).saveText( eq( "P" ), any(), any( SaveOptions.class ) );

        final UpdatePageTool tool = new UpdatePageTool( helper, pm, null );
        final McpSchema.CallToolResult result = tool.execute( Map.of(
            "slug", "P", "content", "new body", "expectedContentHash", currentHash ) );

        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertTrue( text.contains( "\"updated\":false" ) );
        assertTrue( text.contains( "frontmatter validation failed" ) );
        assertTrue( text.contains( "audience" ) );
    }

    @Test
    void execute_surfacesFrontmatterWarningsOnSuccess() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 2 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( "current body" );
        final String currentHash = McpToolUtils.computeContentHash( "current body" );

        // The save filter stashes a non-blocking warning, keyed by the page being saved, during saveText.
        doAnswer( inv -> {
            FrontmatterWarningSink.put( "P", List.of( FieldViolation.of(
                "status", Severity.WARNING, "status.noncanonical", "non-canonical status" ) ) );
            return null;
        } ).when( helper ).saveText( eq( "P" ), any(), any( SaveOptions.class ) );

        final UpdatePageTool tool = new UpdatePageTool( helper, pm, null );
        final McpSchema.CallToolResult result = tool.execute( Map.of(
            "slug", "P", "content", "new body", "expectedContentHash", currentHash ) );

        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertTrue( text.contains( "\"updated\":true" ) );
        assertTrue( text.contains( "frontmatterWarnings" ) );
        assertTrue( text.contains( "status" ) );
    }

    @Test
    void execute_warnsWhenTheEditDropsLiveValueTokens() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 2 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        final String before = "The wiki holds {{wiki:articles}} articles.";
        final java.util.concurrent.atomic.AtomicBoolean saved = new java.util.concurrent.atomic.AtomicBoolean();
        when( pm.getPureText( eq( "P" ), anyInt() ) )
            .thenAnswer( inv -> saved.get() ? "The wiki holds 1,100 articles." : before );
        doAnswer( inv -> { saved.set( true ); return null; } )
            .when( helper ).saveText( eq( "P" ), any(), any( SaveOptions.class ) );

        final McpSchema.CallToolResult result = new UpdatePageTool( helper, pm, null ).execute( Map.of(
            "slug", "P", "content", "The wiki holds 1,100 articles.",
            "expectedContentHash", McpToolUtils.computeContentHash( before ) ) );

        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertTrue( text.contains( "\"updated\":true" ), text );
        assertTrue( text.contains( "livevalues.lost" ), text );
        assertTrue( text.contains( "wiki:articles" ), text );
    }

    @Test
    void execute_doesNotWarnWhenTokensSurvive() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 2 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        final String text0 = "The wiki holds {{wiki:articles}} articles.";
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( text0 );

        final McpSchema.CallToolResult result = new UpdatePageTool( helper, pm, null ).execute( Map.of(
            "slug", "P", "content", text0 + " More.", "expectedContentHash", McpToolUtils.computeContentHash( text0 ) ) );

        assertFalse( ( (McpSchema.TextContent) result.content().get( 0 ) ).text().contains( "livevalues.lost" ) );
    }

    @Test
    void execute_doesNotSurfaceAnotherPagesFrontmatterWarnings() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 2 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( "current body" );
        final String currentHash = McpToolUtils.computeContentHash( "current body" );

        // Saving page "P" triggers a NESTED save of a different page (e.g. a regenerated index),
        // whose validation stashes a foreign over-length-summary warning. Page "P" has none of its
        // own. The tool must drain only its own page's warnings — never the nested page's.
        // Pre-fix (a flat per-thread sink), the foreign "188" leaked into P's response.
        doAnswer( inv -> {
            FrontmatterWarningSink.put( "P", List.of() );
            FrontmatterWarningSink.put( "GeneratedIndex", List.of( FieldViolation.of(
                "summary", Severity.WARNING, "summary.length",
                "'summary' should be 50–160 characters (is 188)." ) ) );
            return null;
        } ).when( helper ).saveText( eq( "P" ), any(), any( SaveOptions.class ) );

        final UpdatePageTool tool = new UpdatePageTool( helper, pm, null );
        final McpSchema.CallToolResult result = tool.execute( Map.of(
            "slug", "P", "content", "new body", "expectedContentHash", currentHash ) );

        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertTrue( text.contains( "\"updated\":true" ) );
        assertFalse( text.contains( "188" ), "must not leak a nested page's summary-length warning" );
        assertFalse( text.contains( "frontmatterWarnings" ), "page P has no warnings of its own" );
    }

    @Test
    void execute_preservesExistingFrontmatterWhenBodyOnlyContent() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 3 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        final String current = "---\ntitle: My Title\ntype: article\ncluster: my-cluster\n"
            + "tags:\n- a\n- b\nsummary: old summary text here\n---\n# Body\n\noriginal text";
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( current );
        final String hash = McpToolUtils.computeContentHash( current );

        final ArgumentCaptor< SaveOptions > opts = ArgumentCaptor.forClass( SaveOptions.class );
        final UpdatePageTool tool = new UpdatePageTool( helper, pm, null );
        tool.setDefaultAuthor( "bot" );
        // Body-only content + a single-field metadata edit must NOT drop the other fields.
        tool.execute( Map.of( "slug", "P", "content", "# Body\n\nnew text",
            "metadata", Map.of( "summary", "a brand new summary that is over fifty characters long" ),
            "expectedContentHash", hash ) );

        verify( helper ).saveText( eq( "P" ), any(), opts.capture() );
        final Map< String, Object > saved = opts.getValue().metadata();
        assertEquals( "My Title", saved.get( "title" ), "title preserved" );
        assertEquals( "article", saved.get( "type" ), "type preserved" );
        assertEquals( "my-cluster", saved.get( "cluster" ), "cluster preserved" );
        assertEquals( List.of( "a", "b" ), saved.get( "tags" ), "tags preserved" );
        assertEquals( "a brand new summary that is over fifty characters long",
            saved.get( "summary" ), "summary overridden" );
        assertTrue( opts.getValue().replaceMetadata() );
    }

    @Test
    void execute_metadataOnlyEditKeepsBody() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 4 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        final String current = "---\ntitle: T\ncluster: c\n---\n# Heading\n\nthe original body line";
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( current );
        final String hash = McpToolUtils.computeContentHash( current );

        final ArgumentCaptor< String > body = ArgumentCaptor.forClass( String.class );
        final ArgumentCaptor< SaveOptions > opts = ArgumentCaptor.forClass( SaveOptions.class );
        final UpdatePageTool tool = new UpdatePageTool( helper, pm, null );
        tool.setDefaultAuthor( "bot" );
        // No "content" key at all — a metadata-only edit.
        tool.execute( Map.of( "slug", "P",
            "metadata", Map.of( "summary", "added summary that comfortably exceeds fifty chars here" ),
            "expectedContentHash", hash ) );

        verify( helper ).saveText( eq( "P" ), body.capture(), opts.capture() );
        assertTrue( body.getValue().contains( "the original body line" ), "body unchanged" );
        assertEquals( "T", opts.getValue().metadata().get( "title" ), "title preserved" );
        assertEquals( "added summary that comfortably exceeds fifty chars here",
            opts.getValue().metadata().get( "summary" ), "summary added" );
    }

    // --- removeKeys: retiring a frontmatter field -------------------------------------------
    // The merge is otherwise unconditional (existing frontmatter is always the base), so
    // without this there is no way to retire a field through the MCP surface at all.

    @Test
    void execute_removeKeysDeletesTheField() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 3 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        final String current = "---\ntitle: T\ncluster: c\nhubs:\n- MLHub\n---\nbody";
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( current );

        final ArgumentCaptor< SaveOptions > opts = ArgumentCaptor.forClass( SaveOptions.class );
        final UpdatePageTool tool = new UpdatePageTool( helper, pm, null );
        tool.execute( Map.of( "slug", "P", "removeKeys", List.of( "hubs" ),
            "expectedContentHash", McpToolUtils.computeContentHash( current ) ) );

        verify( helper ).saveText( eq( "P" ), anyString(), opts.capture() );
        assertFalse( opts.getValue().metadata().containsKey( "hubs" ), "hubs must be gone" );
        assertEquals( "T", opts.getValue().metadata().get( "title" ), "untouched fields preserved" );
        assertEquals( "c", opts.getValue().metadata().get( "cluster" ) );
    }

    /** Removal must win over the merge, so one call can both set a field and retire another. */
    @Test
    void execute_removeKeysAppliesAfterTheMetadataMerge() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 3 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        final String current = "---\ntitle: T\ncluster: c\nhubs:\n- MLHub\n---\nbody";
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( current );

        final ArgumentCaptor< SaveOptions > opts = ArgumentCaptor.forClass( SaveOptions.class );
        final UpdatePageTool tool = new UpdatePageTool( helper, pm, null );
        tool.execute( Map.of( "slug", "P",
            "metadata", Map.of( "cluster", List.of( "c", "second" ) ),
            "removeKeys", List.of( "hubs" ),
            "expectedContentHash", McpToolUtils.computeContentHash( current ) ) );

        verify( helper ).saveText( eq( "P" ), anyString(), opts.capture() );
        assertFalse( opts.getValue().metadata().containsKey( "hubs" ) );
        assertEquals( List.of( "c", "second" ), opts.getValue().metadata().get( "cluster" ) );
    }

    /**
     * canonical_id is the page's rename-stable identity. Removing it would make the save-time
     * filter mint a fresh one, silently orphaning the page's history and every citation
     * pinned to it — so the tool refuses rather than letting an agent do that by accident.
     */
    @Test
    void execute_removeKeysRefusesCanonicalId() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 3 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        final String current = "---\ncanonical_id: 01HAA000000000000000000000\ntitle: T\n---\nbody";
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( current );

        final UpdatePageTool tool = new UpdatePageTool( helper, pm, null );
        final McpSchema.CallToolResult result = tool.execute( Map.of( "slug", "P",
            "removeKeys", List.of( "canonical_id" ),
            "expectedContentHash", McpToolUtils.computeContentHash( current ) ) );

        final String text = ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text();
        assertTrue( text.contains( "canonical_id" ), "the refusal must name the key: " + text );
        verify( helper, never() ).saveText( anyString(), anyString(), any() );
    }

    /** Retiring a field the page never had is a no-op, not an error. */
    @Test
    void execute_removeKeysIgnoresAbsentFields() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 3 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        final String current = "---\ntitle: T\n---\nbody";
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( current );

        final ArgumentCaptor< SaveOptions > opts = ArgumentCaptor.forClass( SaveOptions.class );
        final UpdatePageTool tool = new UpdatePageTool( helper, pm, null );
        tool.execute( Map.of( "slug", "P", "removeKeys", List.of( "hubs" ),
            "expectedContentHash", McpToolUtils.computeContentHash( current ) ) );

        verify( helper ).saveText( eq( "P" ), anyString(), opts.capture() );
        assertEquals( "T", opts.getValue().metadata().get( "title" ) );
    }

    /** removeKeys alone is a legitimate edit — it must not trip the "nothing to do" guard. */
    @Test
    void execute_removeKeysAloneIsAValidEdit() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 3 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        final String current = "---\ntitle: T\nhubs:\n- MLHub\n---\nbody";
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( current );

        final UpdatePageTool tool = new UpdatePageTool( helper, pm, null );
        tool.execute( Map.of( "slug", "P", "removeKeys", List.of( "hubs" ),
            "expectedContentHash", McpToolUtils.computeContentHash( current ) ) );

        verify( helper ).saveText( eq( "P" ), anyString(), any() );
    }

    @Test
    void execute_errorsWhenNeitherContentNorMetadata() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 2 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( "---\ntitle: T\n---\nbody" );
        final String hash = McpToolUtils.computeContentHash( "---\ntitle: T\n---\nbody" );

        final UpdatePageTool tool = new UpdatePageTool( helper, pm, null );
        final McpSchema.CallToolResult result = tool.execute( Map.of(
            "slug", "P", "expectedContentHash", hash ) );

        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertTrue( text.contains( "nothing to update" ) );
        verify( helper, never() ).saveText( anyString(), any(), any( SaveOptions.class ) );
    }

    @Test
    void execute_newContentHashIsHashOfPersistedTextNotReconstruction() throws Exception {
        // The save pipeline (StructuralSpinePageFilter injecting canonical_id,
        // frontmatter/line-ending normalization, etc.) can rewrite the stored text so
        // it differs from any tool-side reconstruction. The returned newContentHash
        // must be the hash of the ACTUAL persisted text — identical to what a later
        // read_page returns — so the agent can chain edits without a read-after-write.
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 2 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        // 1st getPureText: the pre-save optimistic-lock check. 2nd: the post-save
        // re-read of the persisted text (which the save pipeline rewrote).
        final String persisted = "---\ncanonical_id: 01ABCDEF\ntitle: P\n---\n\nnew body\n";
        when( pm.getPureText( eq( "P" ), anyInt() ) )
            .thenReturn( "current body", persisted );

        final String currentHash = McpToolUtils.computeContentHash( "current body" );
        final String persistedHash = McpToolUtils.computeContentHash( persisted );

        final UpdatePageTool tool = new UpdatePageTool( helper, pm, null );
        tool.setDefaultAuthor( "bot" );
        final McpSchema.CallToolResult result = tool.execute( Map.of(
            "slug", "P",
            "content", "new body",
            "expectedContentHash", currentHash ) );

        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertTrue( text.contains( "\"updated\":true" ), text );
        assertTrue( text.contains( "\"newContentHash\":\"" + persistedHash + "\"" ),
            "newContentHash must equal the hash of the actual persisted text, not a "
            + "reconstruction of the submitted body: " + text );
    }

    @Test
    void execute_failsOnHashMismatch() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        when( pm.getPage( "P" ) ).thenReturn( mock( Page.class ) );
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( "drift body" );

        final UpdatePageTool tool = new UpdatePageTool( helper, pm, null );
        tool.setDefaultAuthor( "bot" );
        final McpSchema.CallToolResult result = tool.execute( Map.of(
            "slug", "P",
            "content", "new body",
            "expectedContentHash", "staleHashValue" ) );

        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertTrue( text.contains( "\"updated\":false" ) );
        assertTrue( text.contains( "hash mismatch" ) );
        assertTrue( text.contains( "\"currentHash\"" ) );
        // McpServerCritique2026 #3: hash-mismatch responses must include the
        // current page state so the agent can rebase without re-reading.
        assertTrue( text.contains( "\"latestContent\"" ),
            "hash-mismatch response should carry latestContent: " + text );
        assertTrue( text.contains( "drift body" ),
            "latestContent should be the actual current page text: " + text );
        verify( helper, never() ).saveText( anyString(), anyString(), any( SaveOptions.class ) );
    }

    @Test
    void execute_failsWhenPageDoesNotExist() {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        when( pm.getPage( "Missing" ) ).thenReturn( null );

        final UpdatePageTool tool = new UpdatePageTool( helper, pm, null );
        final McpSchema.CallToolResult result = tool.execute( Map.of(
            "slug", "Missing",
            "content", "body",
            "expectedContentHash", "doesNotMatter" ) );

        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertTrue( text.contains( "\"updated\":false" ) );
        assertTrue( text.contains( "not found" ) );
    }

    @Test
    void execute_returnsErrorOnBlankPageName() {
        final UpdatePageTool tool = new UpdatePageTool(
            helperMock(), mock( PageManager.class ), null );
        final McpSchema.CallToolResult result = tool.execute( Map.of(
            "slug", "",
            "content", "body",
            "expectedContentHash", "h" ) );
        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertTrue( text.contains( "slug is required" ) );
    }

    @Test
    void execute_returnsErrorOnBlankHash() {
        final UpdatePageTool tool = new UpdatePageTool(
            helperMock(), mock( PageManager.class ), null );
        final McpSchema.CallToolResult result = tool.execute( Map.of(
            "slug", "P",
            "content", "body",
            "expectedContentHash", "" ) );
        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertTrue( text.contains( "expectedContentHash required" ) );
    }

    @Test
    void execute_refusesSystemPage() throws Exception {
        // Defends shipped CSS / menu / help pages: even if the agent has a valid
        // contentHash for a system page, the tool must refuse to write.
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final SystemPageRegistry sys = mock( SystemPageRegistry.class );
        when( sys.isSystemPage( "CSSRibbon" ) ).thenReturn( true );

        final UpdatePageTool tool = new UpdatePageTool( helper, pm, sys );
        tool.setDefaultAuthor( "bot" );
        final McpSchema.CallToolResult result = tool.execute( Map.of(
            "slug", "CSSRibbon",
            "content", ".malicious { display: none }",
            "expectedContentHash", "anything" ) );

        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertTrue( text.contains( "\"updated\":false" ) );
        assertTrue( text.contains( "system page" ),
            "refusal must explain why so the agent doesn't retry mindlessly" );
        verify( helper, never() ).saveText( anyString(), anyString(), any( SaveOptions.class ) );
        // Refusal happens before the page lookup so we never hit pageManager.getPage either.
        verify( pm, never() ).getPage( anyString() );
    }

    @Test
    void execute_allowsMcpEditableSystemPage() throws Exception {
        // About is a system page but is MCP-editable (editorial default content),
        // so update_page must NOT refuse it — it proceeds past the system-page guard.
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final SystemPageRegistry sys = mock( SystemPageRegistry.class );
        when( sys.isSystemPage( "About" ) ).thenReturn( true );
        when( sys.isMcpEditable( "About" ) ).thenReturn( true );
        // Page absent → tool returns "not found", proving it got past the system-page guard.
        when( pm.getPage( "About" ) ).thenReturn( null );

        final UpdatePageTool tool = new UpdatePageTool( helper, pm, sys );
        tool.setDefaultAuthor( "bot" );
        final McpSchema.CallToolResult result = tool.execute( Map.of(
            "slug", "About",
            "content", "# About\n\nupdated",
            "expectedContentHash", "anything" ) );

        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertFalse( text.contains( "system page" ),
            "an MCP-editable system page must not be refused" );
        assertTrue( text.contains( "not found" ),
            "execution proceeds past the system-page guard to the page lookup" );
        verify( pm ).getPage( "About" );
    }

    @Test
    void execute_doesNotRefuseMainAsASystemPageWithTheDefaultRegistry() throws Exception {
        final com.wikantik.content.DefaultSystemPageRegistry sys = new com.wikantik.content.DefaultSystemPageRegistry();
        sys.initialize( mock( com.wikantik.api.core.Engine.class ), new java.util.Properties() );
        final PageManager pm = mock( PageManager.class );
        when( pm.getPage( "Main" ) ).thenReturn( null );

        final UpdatePageTool tool = new UpdatePageTool( helperMock(), pm, sys );
        tool.setDefaultAuthor( "bot" );
        final String text = textOf( tool.execute( Map.of(
            "slug", "Main", "content", "# Main", "expectedContentHash", "anything" ) ) );

        assertFalse( text.contains( "system page" ), text );
        verify( pm ).getPage( "Main" );
    }

    @Test
    void execute_returnsErrorOnRuntimeExceptionFromPageManager() {
        final PageManager pm = mock( PageManager.class );
        when( pm.getPage( anyString() ) ).thenThrow( new RuntimeException( "DB offline" ) );
        final UpdatePageTool tool = new UpdatePageTool(
            helperMock(), pm, null );
        final McpSchema.CallToolResult result = tool.execute( Map.of(
            "slug", "P",
            "content", "body",
            "expectedContentHash", "h" ) );
        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertTrue( text.contains( "DB offline" ) );
    }

    private static String textOf( final McpSchema.CallToolResult r ) {
        return ( (McpSchema.TextContent) r.content().get( 0 ) ).text();
    }

    private static com.google.gson.JsonObject jsonOf( final McpSchema.CallToolResult r ) {
        return com.google.gson.JsonParser.parseString( textOf( r ) ).getAsJsonObject();
    }

    @Test
    void execute_reportsTheNextVersionAndThePageName() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 4 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( "cur" );

        final var json = jsonOf( new UpdatePageTool( helperMock(), pm, null ).execute( Map.of(
            "slug", "P", "content", "new", "expectedContentHash", McpToolUtils.computeContentHash( "cur" ) ) ) );

        assertEquals( 5, json.get( "newVersion" ).getAsInt() );
        assertEquals( "P", json.get( "pageName" ).getAsString() );
        assertTrue( json.get( "updated" ).getAsBoolean() );
    }

    @Test
    void execute_hashMismatchCarriesTheCurrentHashVersionAndLatestContent() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 7 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( "drifted" );

        final var json = jsonOf( new UpdatePageTool( helper, pm, null ).execute( Map.of(
            "slug", "P", "content", "new", "expectedContentHash", "stale" ) ) );

        assertEquals( "hash mismatch", json.get( "error" ).getAsString() );
        assertEquals( McpToolUtils.computeContentHash( "drifted" ), json.get( "currentHash" ).getAsString() );
        assertEquals( 7, json.get( "currentVersion" ).getAsInt() );
        assertEquals( "drifted", json.get( "latestContent" ).getAsString() );
        verify( helper, never() ).saveText( anyString(), anyString(), any( SaveOptions.class ) );
    }

    @Test
    void execute_hashMismatchOnAPageWithNoTextReportsEmptyLatestContent() throws Exception {
        final PageManager pm = mock( PageManager.class );
        when( pm.getPage( "P" ) ).thenReturn( mock( Page.class ) );
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( null );

        final var json = jsonOf( new UpdatePageTool( helperMock(), pm, null ).execute( Map.of(
            "slug", "P", "content", "new", "expectedContentHash", "stale" ) ) );

        assertEquals( "", json.get( "latestContent" ).getAsString() );
        assertEquals( McpToolUtils.computeContentHash( "" ), json.get( "currentHash" ).getAsString() );
    }

    @Test
    void execute_aPageWithNoStoredTextIsHashedAsEmptyAndCanBeUpdated() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 1 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( null );

        final var json = jsonOf( new UpdatePageTool( helper, pm, null ).execute( Map.of(
            "slug", "P", "content", "first body", "expectedContentHash", McpToolUtils.computeContentHash( "" ) ) ) );

        assertTrue( json.get( "updated" ).getAsBoolean() );
        assertEquals( McpToolUtils.computeContentHash( "" ), json.get( "newContentHash" ).getAsString(),
            "a null re-read after the save hashes as empty text" );
        verify( helper ).saveText( eq( "P" ), eq( "first body" ), any( SaveOptions.class ) );
    }

    @Test
    void execute_carriesTheExistingCanonicalIdForwardWhenTheAgentOmitsIt() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 1 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        final String current = "---\ncanonical_id:  01HAAAAAAAAAAAAAAAAAAAAAAA \ntitle: T\n---\nbody";
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( current );

        new UpdatePageTool( helper, pm, null ).execute( Map.of( "slug", "P", "content", "new body",
            "expectedContentHash", McpToolUtils.computeContentHash( current ) ) );

        final ArgumentCaptor< SaveOptions > opts = ArgumentCaptor.forClass( SaveOptions.class );
        verify( helper ).saveText( eq( "P" ), eq( "new body" ), opts.capture() );
        assertEquals( "01HAAAAAAAAAAAAAAAAAAAAAAA", opts.getValue().metadata().get( "canonical_id" ) );
    }

    @Test
    void execute_aBodyOnlyEditOfAFrontmatterFreePageSavesNoMetadata() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 1 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( "plain" );

        new UpdatePageTool( helper, pm, null ).execute( Map.of( "slug", "P", "content", "plain two",
            "expectedContentHash", McpToolUtils.computeContentHash( "plain" ) ) );

        final ArgumentCaptor< SaveOptions > opts = ArgumentCaptor.forClass( SaveOptions.class );
        verify( helper ).saveText( eq( "P" ), eq( "plain two" ), opts.capture() );
        assertNull( opts.getValue().metadata() );
        assertFalse( opts.getValue().replaceMetadata() );
        assertEquals( "update_page", opts.getValue().changeNote() );
        assertEquals( "markdown", opts.getValue().markupSyntax() );
    }

    @Test
    void execute_staleWarningsLeftBehindByAnEarlierSaveAreNotReported() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 1 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( "cur" );
        FrontmatterWarningSink.put( "P", List.of( FieldViolation.of( "x", Severity.WARNING, "x", "stale one" ) ) );
        com.wikantik.api.content.ContentWarningSink.put( List.of( new com.wikantik.api.content.ContentViolation(
            "body", Severity.WARNING, "C", "stale math", null ) ) );

        final String text = textOf( new UpdatePageTool( helperMock(), pm, null ).execute( Map.of(
            "slug", "P", "content", "new", "expectedContentHash", McpToolUtils.computeContentHash( "cur" ) ) ) );

        assertFalse( text.contains( "stale" ), text );
    }

    // --- edits: anchored body edits (A1/A2), bounded mismatch (A4), hash prefix (A5), A7 hint ---------------

    private static final String CRLF_PAGE = "---\r\ntitle: T\r\ncluster: c\r\n---\r\n# Top\r\n\r\nline one\r\nline two\r\n";

    private PageManager pageHolding( final String text ) {
        final PageManager pm = mock( PageManager.class );
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 2 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( text );
        return pm;
    }

    private String savedBody( final PageSaveHelper helper ) throws Exception {
        final ArgumentCaptor< String > body = ArgumentCaptor.forClass( String.class );
        verify( helper ).saveText( eq( "P" ), body.capture(), any( SaveOptions.class ) );
        return body.getValue();
    }

    private String run( final PageSaveHelper helper, final PageManager pm, final Map< String, Object > args ) {
        final UpdatePageTool tool = new UpdatePageTool( helper, pm, null );
        tool.setDefaultAuthor( "bot" );
        return textOf( tool.execute( args ) );
    }

    private static Map< String, Object > args( final Object... kv ) {
        final Map< String, Object > m = new java.util.LinkedHashMap<>();
        m.put( "slug", "P" );
        for ( int i = 0; i < kv.length; i += 2 ) {
            m.put( (String) kv[ i ], kv[ i + 1 ] );
        }
        return m;
    }

    @Test
    void edits_replaceWithoutAHash_savesTheEditedBody() throws Exception {
        final PageSaveHelper helper = helperMock();
        final String text = run( helper, pageHolding( "---\ntitle: T\n---\nhello world\nbye\n" ),
            args( "edits", List.of( Map.of( "old", "world", "new", "there" ) ) ) );
        assertTrue( text.contains( "\"updated\":true" ), text );
        assertEquals( "hello there\nbye\n", savedBody( helper ) );
    }

    @Test
    void edits_onACrlfPage_matchAcrossLfAndKeepCrlf() throws Exception {
        final PageSaveHelper helper = helperMock();
        final String text = run( helper, pageHolding( CRLF_PAGE ),
            args( "edits", List.of( Map.of( "old", "line one\nline two", "new", "X\nY" ) ) ) );
        assertTrue( text.contains( "\"updated\":true" ), text );
        assertEquals( "# Top\r\n\r\nX\r\nY\r\n", savedBody( helper ) );
    }

    @Test
    void edits_oldWithCrlfMatchesAnLfPage() throws Exception {
        final PageSaveHelper helper = helperMock();
        run( helper, pageHolding( "a\nb\n" ),
            args( "edits", List.of( Map.of( "old", "a\r\nb", "new", "c" ) ) ) );
        assertEquals( "c\n", savedBody( helper ) );
    }

    @Test
    void edits_notUnique_savesNothingAndNamesIndexAndMatches() throws Exception {
        final PageSaveHelper helper = helperMock();
        final String text = run( helper, pageHolding( "x one x two x\n" ),
            args( "edits", List.of( Map.of( "old", "one", "new", "1" ), Map.of( "old", "x", "new", "y" ) ) ) );
        assertTrue( text.contains( "\"updated\":false" ), text );
        assertTrue( text.contains( "edit not applied" ), text );
        assertTrue( text.contains( "\"index\":1" ), text );
        assertTrue( text.contains( "\"matches\":3" ), text );
        verify( helper, never() ).saveText( anyString(), anyString(), any( SaveOptions.class ) );
    }

    @Test
    void edits_noMatch_savesNothingWithZeroMatches() throws Exception {
        final PageSaveHelper helper = helperMock();
        final String text = run( helper, pageHolding( "alpha\n" ),
            args( "edits", List.of( Map.of( "old", "beta", "new", "g" ) ) ) );
        assertTrue( text.contains( "\"index\":0" ) && text.contains( "\"matches\":0" ), text );
        verify( helper, never() ).saveText( anyString(), anyString(), any( SaveOptions.class ) );
    }

    @Test
    void edits_replaceAllReplacesEveryOccurrence_andStillNeedsOne() throws Exception {
        final PageSaveHelper helper = helperMock();
        run( helper, pageHolding( "x a x b x\n" ),
            args( "edits", List.of( Map.of( "old", "x", "new", "y", "replaceAll", true ) ) ) );
        assertEquals( "y a y b y\n", savedBody( helper ) );

        final PageSaveHelper helper2 = helperMock();
        final String text = run( helper2, pageHolding( "q\n" ),
            args( "edits", List.of( Map.of( "old", "x", "new", "y", "replaceAll", true ) ) ) );
        assertTrue( text.contains( "edit not applied" ) && text.contains( "\"matches\":0" ), text );
    }

    @Test
    void edits_areAppliedInOrder_laterOnesSeeEarlierResults() throws Exception {
        final PageSaveHelper helper = helperMock();
        run( helper, pageHolding( "one\n" ), args( "edits", List.of(
            Map.of( "old", "one", "new", "two" ), Map.of( "old", "two", "new", "three" ) ) ) );
        assertEquals( "three\n", savedBody( helper ) );
    }

    @Test
    void edits_doNotTouchFrontmatter() throws Exception {
        final PageSaveHelper helper = helperMock();
        final String text = run( helper, pageHolding( "---\ntitle: T\n---\nbody\n" ),
            args( "edits", List.of( Map.of( "old", "title", "new", "x" ) ) ) );
        assertTrue( text.contains( "\"matches\":0" ), "the frontmatter is not searched: " + text );
    }

    @Test
    void edits_append_putsTextOnItsOwnParagraph() throws Exception {
        final PageSaveHelper helper = helperMock();
        run( helper, pageHolding( "para\n\n\n" ), args( "edits", List.of( Map.of( "append", "tail\n" ) ) ) );
        assertEquals( "para\n\ntail\n", savedBody( helper ) );
    }

    @Test
    void edits_append_addsMissingNewlineAndKeepsCrlf() throws Exception {
        final PageSaveHelper helper = helperMock();
        run( helper, pageHolding( "---\r\ntitle: T\r\n---\r\nlast" ),
            args( "edits", List.of( Map.of( "append", "added" ) ) ) );
        assertEquals( "last\r\n\r\nadded\r\n", savedBody( helper ) );
    }

    @Test
    void edits_append_toAnEmptyBody() throws Exception {
        final PageSaveHelper helper = helperMock();
        run( helper, pageHolding( "---\ntitle: T\n---\n" ), args( "edits", List.of( Map.of( "append", "first" ) ) ) );
        assertEquals( "first\n", savedBody( helper ) );
    }

    @Test
    void edits_append_toAListContinuesTheList() throws Exception {
        final PageSaveHelper helper = helperMock();
        run( helper, pageHolding( "- a\n- b\n" ), args( "edits", List.of( Map.of( "append", "- c" ) ) ) );
        assertEquals( "- a\n- b\n- c\n", savedBody( helper ) );
    }

    private static final String DOC = "# Title\n\nintro\n\n## Alpha\n\nalpha text\n\n### Sub\n\nsub text\n\n## Beta\n\nbeta text\n";

    @Test
    void edits_insertAfterHeading_addsAtTheEndOfTheSectionIncludingSubsections() throws Exception {
        final PageSaveHelper helper = helperMock();
        run( helper, pageHolding( DOC ), args( "edits", List.of(
            Map.of( "insertAfterHeading", "Alpha", "text", "added para" ) ) ) );
        assertEquals( "# Title\n\nintro\n\n## Alpha\n\nalpha text\n\n### Sub\n\nsub text\n\nadded para\n\n## Beta\n\nbeta text\n",
            savedBody( helper ) );
    }

    @Test
    void edits_insertAfterHeading_subsectionEndsAtTheNextSameOrHigherHeading() throws Exception {
        final PageSaveHelper helper = helperMock();
        run( helper, pageHolding( DOC ), args( "edits", List.of(
            Map.of( "insertAfterHeading", "### Sub", "text", "more" ) ) ) );
        assertEquals( "# Title\n\nintro\n\n## Alpha\n\nalpha text\n\n### Sub\n\nsub text\n\nmore\n\n## Beta\n\nbeta text\n",
            savedBody( helper ) );
    }

    @Test
    void edits_insertAfterHeading_lastSectionAndEmptySection() throws Exception {
        final PageSaveHelper helper = helperMock();
        run( helper, pageHolding( "# A\n## B\n# C\nc text\n" ), args( "edits", List.of(
            Map.of( "insertAfterHeading", "B", "text", "in b" ),
            Map.of( "insertAfterHeading", "C", "text", "in c" ) ) ) );
        assertEquals( "# A\n## B\n\nin b\n# C\nc text\n\nin c\n", savedBody( helper ) );
    }

    @Test
    void edits_insertAfterHeading_ignoresHeadingsInsideFences_andKeepsCrlf() throws Exception {
        final PageSaveHelper helper = helperMock();
        final String page = "# A\r\n\r\n```sh\r\n# not a heading\r\n```\r\n\r\n## B\r\n\r\nb\r\n";
        run( helper, pageHolding( page ), args( "edits", List.of(
            Map.of( "insertAfterHeading", "A", "text", "x" ) ) ) );
        // B is a subsection of A, so the end of A's section is after B's text.
        assertEquals( "# A\r\n\r\n```sh\r\n# not a heading\r\n```\r\n\r\n## B\r\n\r\nb\r\n\r\nx\r\n", savedBody( helper ) );

        final PageSaveHelper helper2 = helperMock();
        final String text = run( helper2, pageHolding( page ), args( "edits", List.of(
            Map.of( "insertAfterHeading", "not a heading", "text", "x" ) ) ) );
        assertTrue( text.contains( "edit not applied" ) && text.contains( "\"matches\":0" ), text );
    }

    @Test
    void edits_insertAfterHeading_resolvesByUniquePrefix() throws Exception {
        final PageSaveHelper helper = helperMock();
        run( helper, pageHolding( "## SA-3: a\n\nx\n\n## SA-39: Long, odd: title\n\ny\n" ), args( "edits", List.of(
            Map.of( "insertAfterHeading", "SA-39", "text", "added" ) ) ) );
        assertEquals( "## SA-3: a\n\nx\n\n## SA-39: Long, odd: title\n\ny\n\nadded\n", savedBody( helper ) );
    }

    @Test
    void edits_insertAfterHeading_prefixBoundaryAndExactWins() throws Exception {
        final PageSaveHelper helper = helperMock();
        final String text = run( helper, pageHolding( "## SA-39: x\n\ny\n" ), args( "edits", List.of(
            Map.of( "insertAfterHeading", "SA-3", "text", "z" ) ) ) );
        assertTrue( text.contains( "edit not applied" ) && text.contains( "\"matches\":0" ), text );

        final PageSaveHelper helper2 = helperMock();
        run( helper2, pageHolding( "## Setup\n\na\n\n## Setup on Linux\n\nb\n" ), args( "edits", List.of(
            Map.of( "insertAfterHeading", "Setup", "text", "n" ) ) ) );
        assertEquals( "## Setup\n\na\n\nn\n\n## Setup on Linux\n\nb\n", savedBody( helper2 ) );
    }

    @Test
    void edits_insertAfterHeading_ambiguousPrefixRefusedListingHeadings() throws Exception {
        final PageSaveHelper helper = helperMock();
        final String text = run( helper, pageHolding( "## Setup a\n\nx\n\n## Setup b\n\ny\n" ), args( "edits", List.of(
            Map.of( "insertAfterHeading", "Setup", "text", "z" ) ) ) );
        assertTrue( text.contains( "\"matches\":2" ) && text.contains( "Setup a" ) && text.contains( "Setup b" ), text );
        verify( helper, never() ).saveText( anyString(), anyString(), any( SaveOptions.class ) );
    }

    @Test
    void edits_insertAfterHeading_prefixOnACrlfPage() throws Exception {
        final PageSaveHelper helper = helperMock();
        run( helper, pageHolding( "## SA-39: x\r\n\r\ny\r\n" ), args( "edits", List.of(
            Map.of( "insertAfterHeading", "SA-39", "text", "z" ) ) ) );
        assertEquals( "## SA-39: x\r\n\r\ny\r\n\r\nz\r\n", savedBody( helper ) );
    }

    @Test
    void edits_insertAfterHeading_ambiguousHeadingRefused() throws Exception {
        final PageSaveHelper helper = helperMock();
        final String text = run( helper, pageHolding( "## Notes\n\na\n\n### Notes\n\nb\n" ), args( "edits", List.of(
            Map.of( "insertAfterHeading", "Notes", "text", "x" ) ) ) );
        assertTrue( text.contains( "edit not applied" ) && text.contains( "\"matches\":2" ), text );
        verify( helper, never() ).saveText( anyString(), anyString(), any( SaveOptions.class ) );
    }

    @Test
    void edits_withContent_isRefused() throws Exception {
        final PageSaveHelper helper = helperMock();
        final String text = run( helper, pageHolding( "a\n" ), args( "content", "b",
            "edits", List.of( Map.of( "append", "c" ) ) ) );
        assertTrue( text.contains( "edits" ) && text.contains( "content" ), text );
        verify( helper, never() ).saveText( anyString(), anyString(), any( SaveOptions.class ) );
    }

    @Test
    void edits_withMetadataAndRemoveKeys_isAllowed() throws Exception {
        final PageSaveHelper helper = helperMock();
        final String text = run( helper, pageHolding( "---\ntitle: T\nold: v\n---\nbody\n" ), args(
            "edits", List.of( Map.of( "append", "more" ) ),
            "metadata", Map.of( "summary", "a summary that is long enough to be a reasonable one" ),
            "removeKeys", List.of( "old" ) ) );
        assertTrue( text.contains( "\"updated\":true" ), text );
        final ArgumentCaptor< SaveOptions > opts = ArgumentCaptor.forClass( SaveOptions.class );
        verify( helper ).saveText( eq( "P" ), eq( "body\n\nmore\n" ), opts.capture() );
        assertFalse( opts.getValue().metadata().containsKey( "old" ) );
        assertEquals( "T", opts.getValue().metadata().get( "title" ) );
    }

    @Test
    void edits_aSuppliedHashIsStillEnforced() throws Exception {
        final PageSaveHelper helper = helperMock();
        final String text = run( helper, pageHolding( "a\n" ), args( "expectedContentHash", "stale",
            "edits", List.of( Map.of( "append", "c" ) ) ) );
        assertTrue( text.contains( "hash mismatch" ), text );
        verify( helper, never() ).saveText( anyString(), anyString(), any( SaveOptions.class ) );
    }

    @Test
    void edits_aMatchingHashIsAccepted() throws Exception {
        final PageSaveHelper helper = helperMock();
        final String text = run( helper, pageHolding( "a\n" ), args(
            "expectedContentHash", McpToolUtils.computeContentHash( "a\n" ),
            "edits", List.of( Map.of( "append", "c" ) ) ) );
        assertTrue( text.contains( "\"updated\":true" ), text );
    }

    @Test
    void metadataOnlyWithoutAHash_isStillRefused() throws Exception {
        final PageSaveHelper helper = helperMock();
        final String text = run( helper, pageHolding( "a\n" ), args( "metadata", Map.of( "summary", "s" ) ) );
        assertTrue( text.contains( "expectedContentHash required" ), text );
        verify( helper, never() ).saveText( anyString(), anyString(), any( SaveOptions.class ) );
    }

    @Test
    void edits_malformedEntriesAreRefusedWithTheirIndex() throws Exception {
        final PageSaveHelper helper = helperMock();
        final String text = run( helper, pageHolding( "a\n" ), args( "edits", List.of(
            Map.of( "append", "ok" ), Map.of( "bogus", "x" ) ) ) );
        assertTrue( text.contains( "edit not applied" ) && text.contains( "\"index\":1" ), text );
        verify( helper, never() ).saveText( anyString(), anyString(), any( SaveOptions.class ) );
    }

    @Test
    void hashMismatch_onALargePage_omitsLatestContentAndSaysHow() throws Exception {
        final String big = "x".repeat( 20_001 );
        final PageSaveHelper helper = helperMock();
        final String text = run( helper, pageHolding( big ), args( "content", "new", "expectedContentHash", "stale" ) );
        assertTrue( text.contains( "hash mismatch" ), text );
        assertFalse( text.contains( "latestContent\":" ), "no body above the cap: " + text.length() );
        assertTrue( text.contains( "\"latestContentOmitted\":true" ), text );
        assertTrue( text.contains( "\"totalChars\":20001" ), text );
        assertTrue( text.contains( "read_page" ) && text.contains( "outline" ), text );
        assertTrue( text.length() < 2_000, "answer stays small" );
    }

    @Test
    void hashMismatch_atTheCapStillCarriesLatestContent() throws Exception {
        final String exact = "x".repeat( 20_000 );
        final String text = run( helperMock(), pageHolding( exact ),
            args( "content", "new", "expectedContentHash", "stale" ) );
        assertTrue( text.contains( "latestContent\":" ), text.substring( 0, 200 ) );
        assertFalse( text.contains( "latestContentOmitted" ) );
    }

    @Test
    void expectedContentHash_acceptsASha256Prefix() throws Exception {
        final PageSaveHelper helper = helperMock();
        final String text = run( helper, pageHolding( "cur" ), args( "content", "new",
            "expectedContentHash", "sha256:" + McpToolUtils.computeContentHash( "cur" ) ) );
        assertTrue( text.contains( "\"updated\":true" ), text );
    }

    @Test
    void systemPageRefusal_namesTheWayToChangeOne() throws Exception {
        final SystemPageRegistry sys = mock( SystemPageRegistry.class );
        when( sys.isSystemPage( "CSSRibbon" ) ).thenReturn( true );
        final UpdatePageTool tool = new UpdatePageTool( helperMock(), mock( PageManager.class ), sys );
        final String text = textOf( tool.execute( Map.of( "slug", "CSSRibbon", "content", "x", "expectedContentHash", "h" ) ) );
        assertTrue( text.contains( "system page" ), text );
        assertTrue( text.contains( "mcpEditable" ), text );
        assertFalse( text.contains( "pages-push" ), text );
    }

    @Test
    void unknownArgument_isRefusedListingTheValidNames() throws Exception {
        final PageSaveHelper helper = helperMock();
        final String text = run( helper, pageHolding( "a\n" ), args( "expectedHash", "h", "content", "b" ) );
        assertTrue( text.contains( "expectedHash" ), text );
        assertTrue( text.contains( "expectedContentHash" ) && text.contains( "removeKeys" ) && text.contains( "edits" ), text );
        verify( helper, never() ).saveText( anyString(), anyString(), any( SaveOptions.class ) );
    }

    @Test
    void definition_documentsEditsAndItsExample() {
        final McpSchema.Tool def = new UpdatePageTool( helperMock(), mock( PageManager.class ), null ).definition();
        assertTrue( ToolSchemas.properties( def.inputSchema() ).containsKey( "edits" ) );
        assertFalse( ToolSchemas.required( def.inputSchema() ).contains( "expectedContentHash" ),
            "the hash is optional when edits is the only body change" );
        assertTrue( def.description().contains( "edits" ) );
    }

    // --- round 1 review fixes ------------------------------------------------------------------------

    /** A page store whose text can be changed by "another writer" between the tool's read and its save. */
    private static final class RacingPage {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        volatile String text;
        volatile boolean gone;
        static final String GONE = "\u0000gone";
        final java.util.List< String > expectedHashes = new java.util.ArrayList<>();
        int saveCalls;

        RacingPage( final String initial, final java.util.function.IntFunction< String > otherWriterBeforeSave ) throws Exception {
            text = initial;
            final Page page = mock( Page.class );
            when( page.getVersion() ).thenReturn( 2 );
            when( pm.getPage( "P" ) ).thenAnswer( inv -> gone ? null : page );
            when( pm.getPureText( eq( "P" ), anyInt() ) ).thenAnswer( inv -> text );
            doAnswer( inv -> {
                saveCalls++;
                final String other = otherWriterBeforeSave == null ? null : otherWriterBeforeSave.apply( saveCalls );
                if ( GONE.equals( other ) ) {
                    gone = true;
                    text = null;
                } else if ( other != null ) {
                    text = other;
                }
                final SaveOptions o = inv.getArgument( 2 );
                expectedHashes.add( o.expectedContentHash() );
                if ( o.expectedContentHash() != null
                        && !o.expectedContentHash().equals( McpToolUtils.computeContentHash( text == null ? "" : text ) ) ) {
                    throw new com.wikantik.api.pages.VersionConflictException( "P", -1, -1, true );
                }
                text = inv.getArgument( 1 );
                return null;
            } ).when( helper ).saveText( eq( "P" ), anyString(), any( SaveOptions.class ) );
        }
    }

    @Test
    void race_twoConcurrentAppendsBothSurvive() throws Exception {
        final RacingPage page = new RacingPage( "a\n", n -> n == 1 ? "a\n\nB\n" : null );
        final String answer = run( page.helper, page.pm, args( "edits", List.of( Map.of( "append", "C" ) ) ) );
        assertTrue( answer.contains( "\"updated\":true" ), answer );
        assertEquals( "a\n\nB\n\nC\n", page.text, "the other writer's append is kept, ours is rebuilt on top" );
        assertEquals( 2, page.saveCalls );
    }

    @Test
    void race_withASuppliedHash_answersHashMismatchAndSavesNothing() throws Exception {
        final RacingPage page = new RacingPage( "a\n", n -> "a\n\nB\n" );
        final String answer = run( page.helper, page.pm, args(
            "expectedContentHash", McpToolUtils.computeContentHash( "a\n" ),
            "edits", List.of( Map.of( "append", "C" ) ) ) );
        assertTrue( answer.contains( "hash mismatch" ) && answer.contains( "\"updated\":false" ), answer );
        assertEquals( "a\n\nB\n", page.text );
        assertEquals( 1, page.saveCalls, "no rebuild when the caller pinned a hash" );
    }

    @Test
    void race_contentSaveAnswersHashMismatch() throws Exception {
        final RacingPage page = new RacingPage( "a\n", n -> "changed\n" );
        final String answer = run( page.helper, page.pm, args( "content", "mine",
            "expectedContentHash", McpToolUtils.computeContentHash( "a\n" ) ) );
        assertTrue( answer.contains( "hash mismatch" ), answer );
        assertEquals( "changed\n", page.text );
    }

    @Test
    void race_anAnchorThatVanishedGivesEditNotApplied() throws Exception {
        final RacingPage page = new RacingPage( "keep target\n", n -> n == 1 ? "keep other\n" : null );
        final String answer = run( page.helper, page.pm, args( "edits", List.of( Map.of( "old", "target", "new", "x" ) ) ) );
        assertTrue( answer.contains( "edit not applied" ) && answer.contains( "\"matches\":0" ), answer );
        assertEquals( "keep other\n", page.text );
    }

    @Test
    void race_givesUpAfterThreeAttempts() throws Exception {
        final int[] writes = { 0 };
        final RacingPage page = new RacingPage( "a\n", n -> "a\n" + "w".repeat( ++writes[ 0 ] ) + "\n" );
        final String answer = run( page.helper, page.pm, args( "edits", List.of( Map.of( "append", "C" ) ) ) );
        assertTrue( answer.contains( "hash mismatch" ), answer );
        assertEquals( 3, page.saveCalls );
    }

    @Test
    void everySavePathPinsTheHashOfTheTextItBuiltFrom() throws Exception {
        for ( final Map< String, Object > a : List.of(
                args( "content", "new", "expectedContentHash", McpToolUtils.computeContentHash( "cur" ) ),
                args( "edits", List.of( Map.of( "old", "cur", "new", "x" ) ) ),
                args( "metadata", Map.of( "summary", "s" ), "expectedContentHash", McpToolUtils.computeContentHash( "cur" ) ) ) ) {
            final RacingPage page = new RacingPage( "cur", null );
            run( page.helper, page.pm, a );
            assertEquals( List.of( McpToolUtils.computeContentHash( "cur" ) ), page.expectedHashes, a.keySet().toString() );
        }
    }

    @Test
    void edits_overlappingMatchesCountAsSeparateMatches() throws Exception {
        final PageSaveHelper helper = helperMock();
        String text = run( helper, pageHolding( "ab ab ab\n" ), args( "edits", List.of( Map.of( "old", "ab ab", "new", "x" ) ) ) );
        assertTrue( text.contains( "\"matches\":2" ), text );
        text = run( helper, pageHolding( "a\n\n\nb\n" ), args( "edits", List.of( Map.of( "old", "\n\n", "new", "-" ) ) ) );
        assertTrue( text.contains( "\"matches\":2" ), text );
        verify( helper, never() ).saveText( anyString(), anyString(), any( SaveOptions.class ) );
    }

    @Test
    void edits_anItemHoldingTwoKindsIsRefusedWithItsIndex() throws Exception {
        final PageSaveHelper helper = helperMock();
        final String text = run( helper, pageHolding( "a\n" ), args( "edits", List.of( Map.of( "append", "ok" ),
            Map.of( "old", "a", "new", "b", "append", "c" ) ) ) );
        assertTrue( text.contains( "edit not applied" ) && text.contains( "\"index\":1" ) && text.contains( "more than one kind" ), text );
        verify( helper, never() ).saveText( anyString(), anyString(), any( SaveOptions.class ) );
    }

    @Test
    void edits_unknownKeysInAnItemAreRefusedNamingTheValidOnes() throws Exception {
        final PageSaveHelper helper = helperMock();
        final String text = run( helper, pageHolding( "a\n" ), args( "edits", List.of(
            Map.of( "old", "a", "new", "b", "replace_all", true ) ) ) );
        assertTrue( text.contains( "replace_all" ) && text.contains( "replaceAll" ), text );
        final String text2 = run( helper, pageHolding( "a\n" ), args( "edits", List.of( Map.of( "append", "x", "text", "y" ) ) ) );
        assertTrue( text2.contains( "unknown key" ) && text2.contains( "text" ), text2 );
        verify( helper, never() ).saveText( anyString(), anyString(), any( SaveOptions.class ) );
    }

    @Test
    void edits_setextHeadingsAreSectionBoundariesAndMatchable() throws Exception {
        final PageSaveHelper helper = helperMock();
        run( helper, pageHolding( "Alpha\n-----\nbody\n\nBeta\n=====\nb2\n" ), args( "edits", List.of(
            Map.of( "insertAfterHeading", "Alpha", "text", "added" ) ) ) );
        assertEquals( "Alpha\n-----\nbody\n\nadded\n\nBeta\n=====\nb2\n", savedBody( helper ) );

        final PageSaveHelper helper2 = helperMock();
        run( helper2, pageHolding( "Alpha\n=====\nBeta\n=====\nb2\n" ), args( "edits", List.of(
            Map.of( "insertAfterHeading", "Alpha", "text", "in alpha" ) ) ) );
        assertEquals( "Alpha\n=====\n\nin alpha\nBeta\n=====\nb2\n", savedBody( helper2 ) );
    }

    @Test
    void edits_aThematicBreakAfterABlankLineIsNotAHeading() throws Exception {
        final PageSaveHelper helper = helperMock();
        run( helper, pageHolding( "# T\n\ntext\n\n---\n\nmore\n" ), args( "edits", List.of(
            Map.of( "insertAfterHeading", "T", "text", "x" ) ) ) );
        assertEquals( "# T\n\ntext\n\n---\n\nmore\n\nx\n", savedBody( helper ) );

        final String text = run( helperMock(), pageHolding( "# T\n\ntext\n\n---\n\nmore\n" ), args( "edits", List.of(
            Map.of( "insertAfterHeading", "text", "text", "x" ) ) ) );
        assertTrue( text.contains( "\"matches\":0" ), text );
    }

    @Test
    void edits_closingHashesAreNotPartOfTheHeadingText() throws Exception {
        final PageSaveHelper helper = helperMock();
        run( helper, pageHolding( "## Notes ##\n\nbody\n\n## Next\n" ), args( "edits", List.of(
            Map.of( "insertAfterHeading", "Notes", "text", "n" ) ) ) );
        assertEquals( "## Notes ##\n\nbody\n\nn\n\n## Next\n", savedBody( helper ) );

        final PageSaveHelper helper2 = helperMock();
        run( helper2, pageHolding( "## C#\n\nbody\n" ), args( "edits", List.of(
            Map.of( "insertAfterHeading", "C#", "text", "n" ) ) ) );
        assertEquals( "## C#\n\nbody\n\nn\n", savedBody( helper2 ) );
    }

    @Test
    void edits_aMostlyLfPageWithOneCrlfLineStaysLf() throws Exception {
        final PageSaveHelper helper = helperMock();
        run( helper, pageHolding( "one\ntwo\r\nthree\nfour\n" ), args( "edits", List.of( Map.of( "append", "five" ) ) ) );
        assertEquals( "one\ntwo\nthree\nfour\n\nfive\n", savedBody( helper ) );
    }

    @Test
    void unknownArgument_keysStartingWithUnderscoreAreIgnored() throws Exception {
        final PageSaveHelper helper = helperMock();
        final String text = run( helper, pageHolding( "a\n" ), args( "_meta", Map.of( "progressToken", 1 ),
            "edits", List.of( Map.of( "append", "b" ) ) ) );
        assertTrue( text.contains( "\"updated\":true" ), text );
    }

    @Test
    void edits_thatChangeNothingSaveNothingAndSayUnchanged() throws Exception {
        final PageSaveHelper helper = helperMock();
        final String text = run( helper, pageHolding( "a\n" ), args( "edits", List.of( Map.of( "old", "a", "new", "a" ) ) ) );
        assertTrue( text.contains( "\"updated\":false" ) && text.contains( "\"unchanged\":true" ), text );
        assertTrue( text.contains( "\"contentHash\":\"" + McpToolUtils.computeContentHash( "a\n" ) + "\"" ), text );
        assertFalse( text.contains( "\"error\"" ), text );
        verify( helper, never() ).saveText( anyString(), anyString(), any( SaveOptions.class ) );
    }

    @Test
    void edits_thatWouldMakeABodyStartWithAFrontmatterBlockAreRefused() throws Exception {
        final PageSaveHelper helper = helperMock();
        String text = run( helper, pageHolding( "# Top\n" ), args( "edits", List.of(
            Map.of( "old", "# Top", "new", "---\ntitle: x\n---\n# Top" ) ) ) );
        assertTrue( text.contains( "edit not applied" ) && text.contains( "\"index\":0" ) && text.contains( "frontmatter" ), text );
        text = run( helper, pageHolding( "---\ntitle: T\n---\n" ), args( "edits", List.of(
            Map.of( "append", "---\nx\n---" ) ) ) );
        assertTrue( text.contains( "edit not applied" ) && text.contains( "frontmatter" ), text );
        verify( helper, never() ).saveText( anyString(), anyString(), any( SaveOptions.class ) );
    }

    @Test
    void race_aPageDeletedMidEditIsNotRecreated() throws Exception {
        final RacingPage page = new RacingPage( "a\n", n -> n == 1 ? RacingPage.GONE : null );
        final String answer = run( page.helper, page.pm, args( "edits", List.of( Map.of( "append", "C" ) ) ) );
        assertTrue( answer.contains( "\"updated\":false" ) && answer.contains( "not found" ), answer );
        assertEquals( 1, page.saveCalls, "no second save after the page vanished" );
        assertNull( page.text );
    }

    @Test
    void edits_aListItemFollowedByADashLineIsNotASetextHeading() throws Exception {
        final PageSaveHelper helper = helperMock();
        run( helper, pageHolding( "## Steps\n\n- one\n- two\n---\n\n## Next\n" ), args( "edits", List.of(
            Map.of( "insertAfterHeading", "Steps", "text", "x" ) ) ) );
        assertEquals( "## Steps\n\n- one\n- two\n---\n\nx\n\n## Next\n", savedBody( helper ) );

        final String text = run( helperMock(), pageHolding( "- two\n---\n" ), args( "edits", List.of(
            Map.of( "insertAfterHeading", "- two", "text", "x" ) ) ) );
        assertTrue( text.contains( "\"matches\":0" ), text );
        final String bq = run( helperMock(), pageHolding( "> quote\n---\n" ), args( "edits", List.of(
            Map.of( "insertAfterHeading", "> quote", "text", "x" ) ) ) );
        assertTrue( bq.contains( "\"matches\":0" ), bq );
    }

    @Test
    void save_reportsTheVersionTheSaveWrote() throws Exception {
        final PageManager pm = pageHolding( "a\n" );
        final PageSaveHelper helper = mock( PageSaveHelper.class );
        when( helper.saveTracked( eq( "P" ), anyString(), any( SaveOptions.class ) ) )
            .thenReturn( new com.wikantik.api.pages.SaveOutcome( mock( Page.class ), 7, false ) );
        final String text = run( helper, pm, args( "edits", List.of( Map.of( "append", "b" ) ) ) );
        assertTrue( text.contains( "\"newVersion\":7" ), text );
    }

    @Test
    void save_thatChangedNothingAnswersUnchanged() throws Exception {
        final PageManager pm = pageHolding( "---\ntitle: T\n---\nbody\n" );
        final PageSaveHelper helper = mock( PageSaveHelper.class );
        when( helper.saveTracked( eq( "P" ), anyString(), any( SaveOptions.class ) ) )
            .thenReturn( new com.wikantik.api.pages.SaveOutcome( mock( Page.class ), 2, true ) );
        final String text = run( helper, pm, args( "metadata", Map.of( "title", "T" ),
            "expectedContentHash", McpToolUtils.computeContentHash( "---\ntitle: T\n---\nbody\n" ) ) );
        assertTrue( text.contains( "\"updated\":false" ) && text.contains( "\"unchanged\":true" ), text );
        assertFalse( text.contains( "\"error\"" ), text );
    }

    /** I-4: a save that stored the page but failed afterwards is a success carrying the stored version and a warning. */
    @Test
    void execute_aSavedButPostSaveFailedUpdateIsASuccessWithAWarning() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 2 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( "current body" );
        final String currentHash = McpToolUtils.computeContentHash( "current body" );
        doThrow( new com.wikantik.api.pages.SavedButPostSaveFailedException( "P",
                new com.wikantik.api.pages.SaveOutcome( mock( Page.class ), 3, false ), new RuntimeException( "index down" ) ) )
            .when( helper ).saveText( eq( "P" ), any(), any( SaveOptions.class ) );

        final McpSchema.CallToolResult result = new UpdatePageTool( helper, pm, null ).execute( Map.of(
            "slug", "P", "content", "new body", "expectedContentHash", currentHash ) );

        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertFalse( Boolean.TRUE.equals( result.isError() ), text );
        assertTrue( text.contains( "\"updated\":true" ), text );
        assertTrue( text.contains( "post_save_failed" ), text );
        assertTrue( text.contains( "3" ), text );
    }

    /** BH-A17: a null metadata value is refused (as write_pages does), before anything is saved. */
    @Test
    void execute_refusesANullMetadataValueAndSavesNothing() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final PageSaveHelper helper = helperMock();
        final Page existing = mock( Page.class );
        when( existing.getVersion() ).thenReturn( 2 );
        when( pm.getPage( "P" ) ).thenReturn( existing );
        when( pm.getPureText( eq( "P" ), anyInt() ) ).thenReturn( "current body" );
        final String currentHash = McpToolUtils.computeContentHash( "current body" );

        final java.util.Map< String, Object > metadata = new java.util.HashMap<>();
        metadata.put( "summary", null );
        final McpSchema.CallToolResult result = new UpdatePageTool( helper, pm, null ).execute( Map.of(
            "slug", "P", "metadata", metadata, "expectedContentHash", currentHash ) );

        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertTrue( text.contains( "\"updated\":false" ), text );
        assertEquals( "metadata field 'summary' must not be null; omit the field instead",
            com.google.gson.JsonParser.parseString( text ).getAsJsonObject().get( "error" ).getAsString() );
        verify( helper, never() ).saveText( any(), any(), any( SaveOptions.class ) );
        verify( helper, never() ).saveTracked( any(), any(), any( SaveOptions.class ) );
    }
}
