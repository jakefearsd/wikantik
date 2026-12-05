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

import com.wikantik.util.WikiPageNameValidator;

import com.wikantik.api.content.ContentValidationException;
import com.wikantik.api.core.Page;
import com.wikantik.api.frontmatter.FrontmatterParseException;
import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.api.frontmatter.ParsedPage;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.SystemPageRegistry;
import com.wikantik.api.exceptions.AccessRuleShapeException;
import com.wikantik.api.exceptions.FrontmatterValidationException;
import com.wikantik.api.pages.PageSaveHelper;
import com.wikantik.api.pages.SaveOptions;
import com.wikantik.api.pages.SaveOutcome;
import com.wikantik.api.pages.VersionConflictException;
import com.wikantik.api.providers.PageProvider;
import io.modelcontextprotocol.spec.McpSchema;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP tool: edit an existing wiki page with optimistic locking via
 * {@code expectedContentHash}. On hash mismatch, returns {updated:false,
 * error:"hash mismatch", currentHash, latestContent, currentVersion} —
 * everything the agent needs to rebase its edit without an extra round trip.
 */
public class UpdatePageTool extends DefaultAuthorTool {

    private static final Logger LOG = LogManager.getLogger( UpdatePageTool.class );
    public static final String TOOL_NAME = "update_page";

    /** How often an edits-only call rebuilds its edits on a page that changed under the save. */
    private static final int MAX_SAVE_ATTEMPTS = 3;

    private final PageSaveHelper saveHelper;
    private final PageManager pageManager;
    private final SystemPageRegistry systemPageRegistry;

    public UpdatePageTool( final PageSaveHelper saveHelper, final PageManager pageManager,
                           final SystemPageRegistry systemPageRegistry ) {
        this.saveHelper = saveHelper;
        this.pageManager = pageManager;
        this.systemPageRegistry = systemPageRegistry;
    }

    @Override
    public String name() {
        return TOOL_NAME;
    }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > properties = new LinkedHashMap<>();
        properties.put( "slug", Map.of(
                "type", "string",
                "description", "Name of the existing page to update.",
                "examples", List.of( "HybridRetrieval" )
        ) );
        properties.put( "content", Map.of(
                "type", "string",
                "description", "Optional. The new markdown body (replaces the current body). "
                        + "OMIT it to edit only metadata — the body is then left unchanged. You do "
                        + "NOT need to include the YAML frontmatter; existing frontmatter is "
                        + "preserved automatically. Any frontmatter block you do include here is "
                        + "merged on top of the existing frontmatter, exactly like the metadata argument.",
                "examples", List.of( "# Hybrid Retrieval\n\nUpdated body..." )
        ) );
        properties.put( "edits", Map.of(
                "type", "array",
                "items", Map.of( "type", "object" ),
                "description", "Optional. Anchored edits to the CURRENT body, applied in order, frontmatter "
                        + "excluded; use this instead of content for any change smaller than a rewrite. "
                        + "Each item is one of: {old, new, replaceAll?} (old must occur exactly once unless "
                        + "replaceAll:true); {append} (text added at the end of the body, on its own "
                        + "paragraph); {insertAfterHeading, text} (text added at the end of the section "
                        + "under the heading whose text matches exactly once, or failing an exact match starts with the given text and is the only such heading, e.g. 'SA-39'; any level, ignoring #'s). "
                        + "CRLF and LF match as equal and the page keeps its line endings. If any edit "
                        + "matches zero or several places, NOTHING is saved and the answer is {updated:false, "
                        + "error:'edit not applied', index, matches, reason}. Cannot be combined with content; "
                        + "metadata and removeKeys may accompany it. With edits as the only body change, "
                        + "expectedContentHash is optional (a supplied hash is still enforced).",
                "examples", List.of( List.of(
                        Map.of( "old", "BM25 only", "new", "BM25 + dense (RRF)" ),
                        Map.of( "insertAfterHeading", "Failure modes", "text", "- Embedder offline: BM25 only." ),
                        Map.of( "append", "See also [[HybridRetrieval]]." ) ) )
        ) );
        properties.put( "metadata", Map.of(
                "type", "object",
                "description", "Optional frontmatter fields to MERGE onto the page's existing "
                        + "frontmatter: listed fields are added or overwritten, every other existing "
                        + "field (title, cluster, tags, …) is preserved. update_page never replaces "
                        + "the whole frontmatter, so a one-field edit cannot drop the rest.",
                "examples", List.of( Map.of(
                        "summary", "BM25 + dense (RRF), fail-closed BM25 fallback.",
                        "tags", List.of( "retrieval", "search" )
                ) )
        ) );
        properties.put( "removeKeys", Map.of(
                "type", "array",
                "items", Map.of( "type", "string" ),
                "description", "Frontmatter keys to DELETE from the page. The metadata merge can "
                        + "only add or overwrite fields, so this is the only way to retire one. "
                        + "Applied after the merge, so a single call can set one field and remove "
                        + "another. Keys the page does not have are ignored. 'canonical_id' cannot "
                        + "be removed — it is the page's rename-stable identity.",
                "examples", List.of( List.of( "hubs" ) )
        ) );
        properties.put( "expectedContentHash", Map.of(
                "type", "string",
                "description", "SHA-256 hex of the page's current raw text — the " +
                        "contentHash returned by read_page (or the newContentHash from a " +
                        "prior update_page). Bare lowercase hex (a 'sha256:' prefix is tolerated). " +
                        "Required for optimistic locking when you send content or only metadata; " +
                        "optional when edits is the only body change.",
                "examples", List.of( "9c3f8a1d4b6e7c2a5f8e1d3b7a9c0e2d4f6a8b1c3e5d7f9a0b2c4d6e8f0a2b4d" )
        ) );

        final Map< String, Object > outputSchema = new LinkedHashMap<>();
        outputSchema.put( "type", "object" );
        outputSchema.put( "examples", List.of(
                Map.of(
                        "pageName", "HybridRetrieval",
                        "updated", true,
                        "newContentHash", "1a2b3c4d5e6f7a8b9c0d1e2f3a4b5c6d7e8f9a0b1c2d3e4f5a6b7c8d9e0f1a2b",
                        "newVersion", 8
                ),
                Map.of(
                        "pageName", "HybridRetrieval",
                        "updated", false,
                        "error", "hash mismatch",
                        "currentHash", "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210",
                        "currentVersion", 9,
                        "latestContent", "---\ntitle: Hybrid Retrieval\n---\n\nUpdated body..."
                ),
                Map.of(
                        "pageName", "HybridRetrieval",
                        "updated", false,
                        "error", "edit not applied",
                        "index", 0,
                        "matches", 2,
                        "reason", "old text matches 2 places; add surrounding text to make it unique, or set replaceAll"
                )
        ) );

        return McpSchema.Tool.builder()
            .name( TOOL_NAME )
            .description( "Edit an existing page with optimistic locking. Frontmatter is " +
                "MERGE-by-default: existing fields are preserved and only what you pass " +
                "(in metadata, or a frontmatter block in content) is overwritten — a one-field " +
                "edit can never wipe the rest. content is optional: omit it to change only " +
                "metadata (body unchanged). Provide content and/or metadata. Returns " +
                "{updated, newContentHash, newVersion} on success or " +
                "{updated:false, error:'hash mismatch', currentHash, currentVersion, latestContent} " +
                "on drift — the agent can rebase against latestContent immediately " +
                "(pages over 20000 characters get latestContentOmitted:true and totalChars " +
                "instead: refetch the part you need with read_page section/outline). " +
                "PREFER edits ({old,new}, {append}, {insertAfterHeading,text}) over resending the whole " +
                "body: it needs no hash, is re-applied if the page changes under the save, and costs a few tokens. " +
                "Unknown argument names are refused. System pages (CSS themes, " +
                "menu fragments, help pages, anything shipped with the wiki) cannot " +
                "be edited via MCP: change the file under docs/wikantik-pages/ and have an operator " +
                "run bin/remote.sh pages-push." )
            .inputSchema( new McpSchema.JsonSchema(
                "object", properties,
                List.of( "slug" ), null, null, null ) )
            .outputSchema( outputSchema )
            .annotations( new McpSchema.ToolAnnotations( null, false, false, true, null, null ) )
            .build();
    }

    @Override
    protected McpSchema.CallToolResult doExecute( final Map< String, Object > arguments ) throws Exception {
        try {
            final String pageName = McpToolUtils.pageSlug( arguments );
            final String unknown = UpdatePageAnswers.unknownArguments( arguments, definition().inputSchema() );
            if ( unknown != null ) {
                LOG.warn( "update_page refused: {}", unknown );
                return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON, unknown );
            }
            final String content = McpToolUtils.getString( arguments, "content" );
            final String expectedHash = UpdatePageAnswers.bareHash( McpToolUtils.getString( arguments, "expectedContentHash" ) );
            final boolean hasEdits = arguments.get( "edits" ) != null;
            if ( hasEdits && content != null ) {
                LOG.warn( "update_page refused for {}: edits together with content", pageName );
                return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON,
                    "send either edits or content, not both",
                    "edits change the current body in place; content replaces it. Use edits for a small change, "
                        + "content for a full rewrite." );
            }
            List< ? > edits = null;
            if ( hasEdits ) {
                if ( !( arguments.get( "edits" ) instanceof List< ? > l ) || l.isEmpty() ) {
                    LOG.warn( "update_page refused for {}: edits is not a non-empty list", pageName );
                    return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON,
                        "edits must be a non-empty list of {old,new} / {append} / {insertAfterHeading,text} objects" );
                }
                edits = l;
            }
            try {
                WikiPageNameValidator.requireValid( pageName, "slug" );
            } catch ( final IllegalArgumentException iae ) {
                McpAudit.logWrite( TOOL_NAME, "rejected-invalid-name", String.valueOf( pageName ), defaultAuthor );
                return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON, iae.getMessage() );
            }
            if ( edits == null && ( expectedHash == null || expectedHash.isBlank() ) ) {
                return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON,
                    "expectedContentHash required" );
            }

            // System pages are write-protected against MCP, except editorial
            // default-content pages (e.g. About) that opt in via isMcpEditable.
            // Destructive ops (delete/rename) stay blocked for all system pages.
            if ( systemPageRegistry != null && systemPageRegistry.isSystemPage( pageName )
                    && !systemPageRegistry.isMcpEditable( pageName ) ) {
                final Map< String, Object > refused = new LinkedHashMap<>();
                refused.put( "pageName", pageName );
                refused.put( "updated", false );
                refused.put( "error", "system page — refusing to edit via MCP" );
                refused.put( "hint", UpdatePageAnswers.SYSTEM_PAGE_HINT );
                McpAudit.logWrite( TOOL_NAME, "refused-system-page", pageName, defaultAuthor );
                return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, refused );
            }

            final Page existing = pageManager.getPage( pageName );
            if ( existing == null ) {
                return UpdatePageAnswers.notFound( pageName );
            }

            @SuppressWarnings( "unchecked" )
            final Map< String, Object > metadata = arguments.get( "metadata" ) instanceof Map< ?, ? >
                ? (Map< String, Object > ) arguments.get( "metadata" ) : null;

            final List< String > removeKeys = new ArrayList<>();
            if ( arguments.get( "removeKeys" ) instanceof Iterable< ? > raw ) {
                for ( final Object key : raw ) {
                    if ( key != null && !key.toString().isBlank() ) {
                        removeKeys.add( key.toString().trim() );
                    }
                }
            }
            // canonical_id is the page's rename-stable identity. Removing it would make the
            // save-time filter mint a fresh one, orphaning the page's history and every citation
            // pinned to it — so refuse rather than let an agent do that by accident.
            if ( removeKeys.contains( "canonical_id" ) ) {
                return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON,
                    "removeKeys cannot remove 'canonical_id'",
                    "canonical_id is the page's stable identity across renames; dropping it would "
                        + "orphan the page's history. Remove the other keys and leave it in place." );
            }
            if ( content == null && edits == null && metadata == null && removeKeys.isEmpty() ) {
                return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON,
                    "provide edits (anchored changes), content (the new body), metadata (frontmatter fields to merge), "
                        + "and/or removeKeys (frontmatter fields to delete) — nothing to update" );
            }

            final Request request = new Request( pageName, content, expectedHash, edits, metadata, removeKeys );
            // Edits with no supplied hash are built against whatever is current, so a save that loses
            // a race for the page (the save guard sees a different text) is rebuilt on the new text.
            final boolean rebuildable = edits != null && ( expectedHash == null || expectedHash.isBlank() );
            for ( int attempt = 1; ; attempt++ ) {
                try {
                    return attemptUpdate( request );
                } catch ( final VersionConflictException conflict ) {
                    if ( rebuildable && attempt < MAX_SAVE_ATTEMPTS ) {
                        LOG.info( "update_page {}: page changed during the save, rebuilding the edits (attempt {})",
                            pageName, attempt + 1 );
                        continue;
                    }
                    LOG.warn( "update_page {}: page changed during the save; answering hash mismatch", pageName );
                    return mismatchAnswer( pageName );
                }
            }
        } catch ( final ContentValidationException | AccessRuleShapeException | FrontmatterValidationException e ) {
            // A save refusal: cite the violations (with excerpt/caret or shape/line) so the agent can fix and retry.
            final String rejectedPage = McpToolUtils.pageSlug( arguments );
            LOG.debug( "update_page refused for {}: {}", rejectedPage, e.getMessage() );
            final Map< String, Object > refused = new LinkedHashMap<>();
            refused.put( "pageName", rejectedPage );
            refused.putAll( SaveRefusals.refusalFor( e, "updated" ) );
            return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, refused );
        }
    }

    /** Everything one update_page call asks for, after validation. */
    private record Request( String pageName, String content, String expectedHash, List< ? > edits,
                            Map< String, Object > metadata, List< String > removeKeys ) {
    }

    /** One read-build-save pass. Throws {@link VersionConflictException} when the page moved before the save. */
    private McpSchema.CallToolResult attemptUpdate( final Request req ) throws Exception {
        final String pageName = req.pageName();
        final Page before = pageManager.getPage( pageName );
        if ( before == null ) {
            // Deleted since the last pass (or since the call began): never recreate it from a blank read.
            LOG.warn( "update_page {}: page no longer exists, nothing saved", pageName );
            return UpdatePageAnswers.notFound( pageName );
        }
        final int versionBefore = before.getVersion();
        final String currentText = pageManager.getPureText( pageName, PageProvider.LATEST_VERSION );
        final String currentHash = McpToolUtils.computeContentHash( currentText == null ? "" : currentText );
        final String expectedHash = req.expectedHash();
        if ( expectedHash != null && !expectedHash.isBlank() && !expectedHash.equals( currentHash ) ) {
            // Background mutations (link-update sweeps, structural-spine enforcement, etc.) move the
            // hash out from under an in-flight edit. Hand the agent the current page state in the same
            // response so it can rebase immediately. Per McpServerCritique2026 #3.
            return mismatchAnswer( pageName, currentText, currentHash );
        }

        // Parse the page's CURRENT frontmatter + body once. update_page is merge-by-default:
        // the existing frontmatter is the base, and only the fields the caller passes (in
        // metadata, or in a frontmatter block inside content) override it. The graceful parser
        // keeps a page with already-broken frontmatter updatable.
        final ParsedPage existingParsed = FrontmatterParser.parse( currentText == null ? "" : currentText );
        final String existingCanonicalId = extractCanonicalId( currentText );

        // content is optional: when omitted, keep the existing body unchanged and update only
        // the frontmatter. Feed the existing body (frontmatter already stripped) to the
        // normalizer so its body() round-trips unchanged.
        String contentToNormalize = req.content() != null ? req.content() : existingParsed.body();
        if ( req.edits() != null ) {
            final BodyEdits.Result applied = BodyEdits.apply( existingParsed.body(), req.edits(),
                EditText.majorityCrlf( currentText ) );
            if ( !applied.ok() ) {
                LOG.warn( "update_page edit {} not applied on {}: {} ({} matches)",
                    applied.index(), pageName, applied.reason(), applied.matches() );
                return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON,
                    UpdatePageAnswers.editNotApplied( pageName, applied ) );
            }
            contentToNormalize = applied.body();
        }

        // Normalize agent input: parse any embedded frontmatter strictly, merge with the explicit
        // metadata arg (explicit wins), and let saveHelper re-emit YAML via FrontmatterWriter.
        final FrontmatterNormalizer.Normalized normalized;
        try {
            normalized = FrontmatterNormalizer.normalize( contentToNormalize, req.metadata(), existingCanonicalId );
        } catch ( final FrontmatterParseException fpe ) {
            final Map< String, Object > parseFail = new LinkedHashMap<>();
            parseFail.put( "pageName", pageName );
            parseFail.putAll( SaveRefusals.parseError( fpe, "updated" ) );
            return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, parseFail );
        }
        // Merge: existing frontmatter is the base; content-frontmatter + the explicit metadata arg
        // override field-by-field. Removal runs AFTER the merge so one call can set one field and
        // retire another.
        final Map< String, Object > mergedMetadata = new LinkedHashMap<>( existingParsed.metadata() );
        mergedMetadata.putAll( normalized.metadata() );
        for ( final String key : req.removeKeys() ) {
            mergedMetadata.remove( key );
        }
        final boolean hasMetadata = !mergedMetadata.isEmpty();

        if ( req.edits() != null && req.metadata() == null && req.removeKeys().isEmpty()
                && normalized.body().equals( existingParsed.body() ) ) {
            LOG.info( "update_page {}: edits left the body unchanged, nothing saved", pageName );
            return UpdatePageAnswers.unchanged( pageName, currentHash );
        }

        SaveWarnings.clear();
        // expectedContentHash makes the save itself the lock: PageSaveHelper checks it under the page's
        // save lock, so a write that landed after the read above is refused, never silently overwritten.
        final SaveOutcome outcome = saveHelper.saveTracked( pageName, normalized.body(),
            SaveOptions.builder()
                .author( defaultAuthor )
                .changeNote( "update_page" )
                .markupSyntax( "markdown" )
                .expectedContentHash( currentHash )
                .metadata( hasMetadata ? mergedMetadata : null )
                .replaceMetadata( hasMetadata )
                .build() );
        if ( outcome != null && outcome.unchanged() ) {
            LOG.info( "update_page {}: the save changed nothing", pageName );
            return UpdatePageAnswers.unchanged( pageName, currentHash );
        }
        McpAudit.logWrite( TOOL_NAME, "updated", pageName, defaultAuthor );

        // Hash the ACTUAL persisted text — re-read it rather than reconstructing it: save-time
        // filters can rewrite the stored bytes after saveText returns, so newContentHash must come
        // from the same source read_page reports.
        final String savedText = pageManager.getPureText( pageName, PageProvider.LATEST_VERSION );
        final Map< String, Object > ok = new LinkedHashMap<>();
        ok.put( "pageName", pageName );
        ok.put( "updated", true );
        ok.put( "newContentHash", McpToolUtils.computeContentHash( savedText == null ? "" : savedText ) );
        ok.put( "newVersion", McpToolUtils.normalizeVersion( outcome != null && outcome.version() > 0 ? outcome.version() : versionBefore + 1 ) );
        // Reader surfaces show values; an edit that started from one of them drops the tokens: say so.
        SaveWarnings.attach( ok, pageName, com.wikantik.livevalues.LiveValueLoss.warnings( currentText, savedText ) );
        return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, ok );
    }

    private McpSchema.CallToolResult mismatchAnswer( final String pageName ) {
        final String text = pageManager.getPureText( pageName, PageProvider.LATEST_VERSION );
        return mismatchAnswer( pageName, text, McpToolUtils.computeContentHash( text == null ? "" : text ) );
    }

    private McpSchema.CallToolResult mismatchAnswer( final String pageName, final String currentText,
                                                      final String currentHash ) {
        final Page latest = pageManager.getPage( pageName );
        return UpdatePageAnswers.mismatch( pageName, currentText, currentHash, latest == null ? null : latest.getVersion() );
    }

    /**
     * Best-effort extraction of {@code canonical_id} from the current on-disk text.
     * Uses the graceful parser so a page with a malformed frontmatter block (the
     * very thing FrontmatterValidationPageFilter exists to catch on save) still
     * round-trips here without throwing — we'd rather lose the canonical_id pin
     * than refuse to update a page whose frontmatter is already broken.
     */
    private static String extractCanonicalId( final String currentText ) {
        if ( currentText == null || currentText.isEmpty() ) {
            return null;
        }
        final ParsedPage parsed = FrontmatterParser.parse( currentText );
        final Object id = parsed.metadata().get( "canonical_id" );
        if ( id == null ) {
            return null;
        }
        final String s = id.toString().trim();
        return s.isEmpty() ? null : s;
    }
}
