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

import com.wikantik.api.core.Page;
import com.wikantik.api.content.ContentValidationException;
import com.wikantik.api.exceptions.AccessRuleShapeException;
import com.wikantik.api.exceptions.FrontmatterValidationException;
import com.wikantik.api.frontmatter.FrontmatterParseException;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.SystemPageRegistry;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.wikantik.api.pages.PageSaveHelper;
import com.wikantik.api.pages.SaveOptions;
import com.wikantik.api.pages.SavedButPostSaveFailedException;
import io.modelcontextprotocol.spec.McpSchema;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP tool: batch-create new wiki pages. Fails individual pages that already
 * exist (callers should use {@code update_page} for those). Best-effort —
 * one page's failure doesn't stop the rest.
 */
public class WritePagesTool extends DefaultAuthorTool {

    private static final Logger LOG = LogManager.getLogger( WritePagesTool.class );
    public static final String TOOL_NAME = "write_pages";

    private final PageSaveHelper saveHelper;
    private final PageManager pageManager;
    private final SystemPageRegistry systemPageRegistry;
    private final StructuralIndexService structuralIndex;

    public WritePagesTool( final PageSaveHelper saveHelper, final PageManager pageManager,
                           final SystemPageRegistry systemPageRegistry ) {
        this( saveHelper, pageManager, systemPageRegistry, null );
    }

    /** @param structuralIndex resolves a caller-supplied {@code canonical_id} to its owner; may be null (no uniqueness check) */
    public WritePagesTool( final PageSaveHelper saveHelper, final PageManager pageManager,
                           final SystemPageRegistry systemPageRegistry, final StructuralIndexService structuralIndex ) {
        this.saveHelper = saveHelper;
        this.pageManager = pageManager;
        this.systemPageRegistry = systemPageRegistry;
        this.structuralIndex = structuralIndex;
    }

    @Override
    public String name() {
        return TOOL_NAME;
    }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > pageSchema = Map.of(
            "type", "object",
            "properties", Map.of(
                "slug", Map.of( "type", "string" ),
                "content",  Map.of( "type", "string" ),
                "metadata", Map.of( "type", "object" ) ),
            "required", List.of( "slug", "content" ) );
        final Map< String, Object > properties = new LinkedHashMap<>();
        properties.put( "pages", Map.of(
            "type", "array",
            "items", pageSchema,
            "description", "Pages to create. Each item: {slug, content, metadata?}.",
            "examples", List.of( List.of(
                    Map.of(
                            "slug", "AgentMemoryRunbook",
                            "content", "---\ntitle: Agent Memory Runbook\nsummary: How to recover stuck agents.\n---\n\n# Agent Memory Runbook\n\n...",
                            "metadata", Map.of(
                                    "type", "runbook",
                                    "tags", List.of( "agents", "memory", "ops" )
                            )
                    )
            ) )
        ) );

        final Map< String, Object > outputSchema = new LinkedHashMap<>();
        outputSchema.put( "type", "object" );
        outputSchema.put( "examples", List.of( Map.of(
                "results", List.of(
                        Map.of( "pageName", "AgentMemoryRunbook", "created", true )
                ),
                "summary", Map.of( "createdCount", 1, "failedCount", 0 )
        ) ) );

        return McpSchema.Tool.builder()
            .name( TOOL_NAME )
            .description( "Batch-create new wiki pages. Fails individual pages that already exist " +
                "— use update_page for those. Refuses to create pages whose names match the " +
                "system-page registry (CSS themes, menu fragments, help pages, anything shipped " +
                "with the wiki). Per-page {created, error?} results let the agent retry only " +
                "the failures. A related: entry naming another page of the same batch raises no " +
                "related.unresolved warning. A slug containing spaces or other whitespace is refused." )
            .inputSchema( new McpSchema.JsonSchema(
                "object", properties, List.of( "pages" ), null, null, null ) )
            .outputSchema( outputSchema )
            .annotations( new McpSchema.ToolAnnotations( null, false, false, true, null, null ) )
            .build();
    }

    @Override
    @SuppressWarnings( "unchecked" )
    protected McpSchema.CallToolResult doExecute( final Map< String, Object > arguments ) throws Exception {
        final Object rawPages = arguments.get( "pages" );
        if ( !( rawPages instanceof List< ? > ) || ( (List< ? >) rawPages ).isEmpty() ) {
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON,
                "pages must be a non-empty array" );
        }
        final List< Map< String, Object > > pages = (List< Map< String, Object > >) rawPages;

        final java.util.Set< String > createdSlugs = new java.util.HashSet<>();
        final List< Map< String, Object > > results = new ArrayList<>();
        int createdCount = 0;
        for ( final Map< String, Object > p : pages ) {
            // 'slug' only: the declared schema marks it required and the SDK enforces that before execute() runs.
            final String pageName = asString( p.get( "slug" ) );
            final Map< String, Object > entry = writeOne( pageName, asString( p.get( "content" ) ),
                asMap( p.get( "metadata" ) ) );
            results.add( entry );
            if ( Boolean.TRUE.equals( entry.get( "created" ) ) ) {
                createdSlugs.add( pageName );
                createdCount++;
            }
        }
        // Counts failures as everything not created: every path puts a boolean "created" in the entry.
        final int failedCount = results.size() - createdCount;

        results.forEach( r -> SaveWarnings.dropResolvedByBatch( r, createdSlugs ) );
        final Map< String, Object > payload = new LinkedHashMap<>();
        payload.put( "results", results );
        final Map< String, Object > summary = new LinkedHashMap<>();
        summary.put( "total", pages.size() );
        summary.put( "createdCount", createdCount );
        summary.put( "failedCount", failedCount );
        payload.put( "summary", summary );
        return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, payload );
    }

    /**
     * Creates one page of the batch and returns its result entry ({@code created:true}, or {@code created:false}
     * plus the reason). Best-effort by design: nothing here throws, so one bad page never stops the rest.
     * Refusals run cheapest first (name, content, system page, existing page) before any parsing or saving.
     */
    private Map< String, Object > writeOne( final String pageName, final String content,
                                            final Map< String, Object > metadata ) {
        final String author = getDefaultAuthor();   // read once: the shared default can change under a concurrent call
        final Map< String, Object > entry = new LinkedHashMap<>();
        entry.put( "pageName", pageName );
        try {
            NewPageName.requireCreatable( pageName, "slug" );
        } catch ( final IllegalArgumentException iae ) {
            McpAudit.logWrite( TOOL_NAME, "rejected-invalid-name", String.valueOf( pageName ), author );
            return refused( entry, iae.getMessage() );
        }
        if ( content == null ) {
            return refused( entry, "content must not be null" );
        }
        if ( systemPageRegistry != null && systemPageRegistry.isSystemPage( pageName ) ) {
            McpAudit.logWrite( TOOL_NAME, "refused-system-page", pageName, author );
            return refused( entry, "system page — refusing to write via MCP" );
        }
        final Page existing = pageManager.getPage( pageName );
        if ( existing != null ) {
            return refused( entry, "already exists" );
        }
        // Normalize agent input: if content embeds a frontmatter block (the common
        // case where an agent hand-crafts a markdown file), parse it strictly,
        // merge with the explicit metadata arg (explicit wins), and pass the body
        // alone to saveHelper which re-emits YAML via FrontmatterWriter — so values
        // like 'title: Woodworking Joinery: Structural Mechanics' get quoted
        // correctly without the agent having to know YAML rules.
        final FrontmatterNormalizer.Normalized normalized;
        try {
            normalized = FrontmatterNormalizer.normalize( content, metadata );
        } catch ( final FrontmatterParseException fpe ) {
            entry.putAll( SaveRefusals.parseError( fpe, "created" ) );
            return entry;
        }
        final Map< String, Object > mergedMetadata = normalized.metadata();
        for ( final Map.Entry< String, Object > field : mergedMetadata.entrySet() ) {
            if ( field.getValue() == null ) {
                return refused( entry, "metadata field '" + field.getKey()
                    + "' must not be null; omit the field instead" );
            }
        }
        final String idRefusal = canonicalIdRefusal( mergedMetadata );
        if ( idRefusal != null ) {
            return refused( entry, idRefusal );
        }
        SaveWarnings.clear();
        try {
            java.util.List< com.wikantik.api.frontmatter.schema.FieldViolation > extra = java.util.List.of();
            try {
                saveHelper.saveText( pageName, normalized.body(),
                    SaveOptions.builder()
                        .author( author )
                        .changeNote( "write_pages" )
                        .markupSyntax( "markdown" )
                        .metadata( mergedMetadata.isEmpty() ? null : mergedMetadata )
                        .replaceMetadata( true )
                        .build() );
            } catch ( final SavedButPostSaveFailedException stored ) {
                // The page IS stored; only the handling after the write failed. Report success, never "retry".
                LOG.warn( "write_pages: '{}' saved as version {}, but its post-save processing failed: {}",
                    pageName, stored.outcome().version(), stored.getCause(), stored );
                entry.put( "version", stored.outcome().version() );
                extra = java.util.List.of( SaveWarnings.postSaveFailed() );
            }
            McpAudit.logWrite( TOOL_NAME, "created", pageName, author );
            entry.put( "created", true );
            SaveWarnings.attach( entry, pageName, extra );
        } catch ( final ContentValidationException | AccessRuleShapeException | FrontmatterValidationException e ) {
            // The page was refused (math, unreadable access rule #104, or frontmatter schema, ERROR-severity).
            entry.putAll( SaveRefusals.refusalFor( e, "created" ) );
        } catch ( final Exception e ) {
            LOG.error( "write_pages failed for '{}': {}", pageName, e.getMessage(), e );
            refused( entry, e.getMessage() );
        }
        return entry;
    }

    /**
     * A new page's {@code canonical_id} is server-assigned. A blank one is dropped (the structural spine
     * assigns a fresh id); one that another page already owns is refused. Returns the refusal, or null.
     */
    private String canonicalIdRefusal( final Map< String, Object > metadata ) {
        if ( !metadata.containsKey( "canonical_id" ) ) {
            return null;
        }
        final String id = String.valueOf( metadata.get( "canonical_id" ) ).trim();
        if ( id.isEmpty() ) {
            metadata.remove( "canonical_id" );
            return null;
        }
        if ( structuralIndex != null ) {
            final java.util.Optional< String > owner = structuralIndex.resolveSlugFromCanonicalId( id );
            if ( owner != null && owner.isPresent() ) {
                return "canonical_id '" + id + "' already belongs to page '" + owner.get()
                    + "'; omit canonical_id and the server assigns one";
            }
        }
        return null;
    }

    /** Marks {@code entry} as not created, with the reason, and returns it. */
    private static Map< String, Object > refused( final Map< String, Object > entry, final String reason ) {
        entry.put( "created", false );
        entry.put( "error", reason );
        return entry;
    }

    private static String asString( final Object o ) {
        return o == null ? null : o.toString();
    }

    @SuppressWarnings( "unchecked" )
    private static Map< String, Object > asMap( final Object o ) {
        if ( o instanceof Map< ?, ? > ) return (Map< String, Object >) o;
        return null;
    }
}
