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
package com.wikantik.knowledge.mcp;

import com.wikantik.api.livevalues.LiveValues;
import com.wikantik.livevalues.LiveFrontmatter;

import com.wikantik.api.core.Page;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.providers.PageProvider;
import com.google.gson.Gson;
import com.wikantik.attestation.AttestationStore;
import com.wikantik.mcp.AbstractMcpTool;
import com.wikantik.mcp.tools.McpToolUtils;
import com.wikantik.auth.acl.AclDirectiveText;
import com.wikantik.parser.markdown.ReaderText;
import io.modelcontextprotocol.spec.McpSchema;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * MCP tool: batched raw-markdown reads for up to 20 pages per call. Per-page
 * failures (not_found, internal_error) come back as data on a 200 response;
 * the call only fails on input validation (empty slugs, over cap). With
 * {@code approved: true} a page's text is its approved one (DPA-22), or the
 * entry says why there is none.
 *
 * <p>Mirrors the single-page {@code read_page} tool on /wikantik-admin-mcp,
 * but lives on /knowledge-mcp as part of the agent-grade content surface.</p>
 */
public class ReadPagesTool extends AbstractMcpTool {

    private static final Logger LOG = LogManager.getLogger( ReadPagesTool.class );
    public static final String TOOL_NAME = "read_pages";
    private static final int MAX_SLUGS = 20;

    private final PageManager pageManager;
    private final ReadPagesMetrics metrics;
    private final PageViewGate viewGate;

    private final java.util.function.Supplier< LiveValues > liveValues;
    private final java.util.function.Supplier< AttestationStore > attestations;
    private final Approvals notices;

    public ReadPagesTool( final PageManager pageManager, final ReadPagesMetrics metrics ) {
        this( pageManager, metrics, PageViewGate.ALLOW_ALL );
    }

    public ReadPagesTool( final PageManager pageManager, final ReadPagesMetrics metrics,
                          final PageViewGate viewGate ) {
        this( pageManager, metrics, viewGate, () -> null );
    }

    /** As above; {@code liveValues} is resolved per call (it registers after boot) and null means tokens stay verbatim. */
    public ReadPagesTool( final PageManager pageManager, final ReadPagesMetrics metrics,
                          final PageViewGate viewGate, final java.util.function.Supplier< LiveValues > liveValues ) {
        this( pageManager, metrics, viewGate, liveValues, () -> null );
    }

    /** As above; {@code attestations} is resolved per {@code approved} call and null means the feature is off. */
    public ReadPagesTool( final PageManager pageManager, final ReadPagesMetrics metrics,
                          final PageViewGate viewGate, final java.util.function.Supplier< LiveValues > liveValues,
                          final java.util.function.Supplier< AttestationStore > attestations ) {
        this( pageManager, metrics, viewGate, liveValues, attestations, Approvals.NONE );
    }

    ReadPagesTool( final PageManager pageManager, final ReadPagesMetrics metrics, final PageViewGate viewGate,
                   final java.util.function.Supplier< LiveValues > liveValues,
                   final java.util.function.Supplier< AttestationStore > attestations, final Approvals notices ) {
        this.notices = notices;
        this.attestations = attestations;
        this.liveValues = liveValues;
        this.pageManager = pageManager;
        this.metrics = metrics;
        this.viewGate = viewGate == null ? PageViewGate.ALLOW_ALL : viewGate;
    }

    @Override
    public String name() {
        return TOOL_NAME;
    }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > slugsProp = new LinkedHashMap<>();
        slugsProp.put( "type", "array" );
        slugsProp.put( "items", Map.of( "type", "string" ) );
        slugsProp.put( "minItems", 1 );
        slugsProp.put( "maxItems", MAX_SLUGS );
        slugsProp.put( "description", "Page slugs to read in one batch (max " + MAX_SLUGS + ")." );
        slugsProp.put( "examples", List.of( List.of( "HybridRetrieval", "AgentGradeContentDesign" ) ) );

        final Map< String, Object > properties = new LinkedHashMap<>();
        properties.put( "slugs", slugsProp );
        properties.put( "heading", Map.of(
                "type", "string",
                "description", "Return only the section under this heading, from its heading line to the next heading "
                        + "of the same or a higher level (sub-sections included), without the frontmatter. Matches the "
                        + "heading text (case-insensitive, emphasis and backticks ignored) or its anchor, the fragment "
                        + "after '#' in a section URL; failing both, a start only one heading has ('SA-92'). "
                        + "With several matches the first is returned and headingMatches counts them. A page without the heading answers {slug, error: heading_not_found, headings}.",
                "examples", List.of( "Failure modes" ) ) );

        properties.put( "full", Map.of(
                "type", "boolean",
                "description", "Rarely needed. Return one page or section whole although it is above about 45,000 "
                        + "characters; many clients then show only the path of a file. Works for a single slug only: with "
                        + "several, the largest still come as their beginning plus an outline.",
                "examples", List.of( false ) ) );

        properties.put( "approved", Map.of(
                "type", "boolean",
                "description", "Return each page's approved text in place of the current one: the version named by the "
                        + "newest approval that is not withdrawn.",
                "examples", List.of( false ) ) );

        final Map< String, Object > missingEntry = new LinkedHashMap<>();
        missingEntry.put( "slug", "Missing" );
        missingEntry.put( "content", null );
        missingEntry.put( "error", "not_found" );

        final Map< String, Object > outputSchema = new LinkedHashMap<>();
        outputSchema.put( "type", "object" );
        outputSchema.put( "examples", List.of( Map.of(
                "pages", List.of(
                        Map.of( "slug", "HybridRetrieval", "content", "---\ntitle: Hybrid Retrieval\n---\n# Hybrid Retrieval\n…" ),
                        missingEntry
                ) ) ) );

        return McpSchema.Tool.builder()
                .name( TOOL_NAME )
                .description( "Batched raw-markdown read for up to " + MAX_SLUGS + " pages. " +
                              "Per-page failures (not_found, internal_error) are returned as data on " +
                              "a 200 response; the call only fails on input validation. Use " +
                              "get_page for a single-page metadata fetch when you only need the summary. " +
                              "Pass heading to read one section of each page instead of the whole page " +
                              "(e.g. a section assemble_bundle returned a part of). A page that would make the answer too " +
                              "large comes with truncated: true, its beginning, totalChars and an outline [{heading, level, " +
                              "chars}] whose heading values can be passed back as heading. A page that fits always comes whole. " +
                              "A page with a design approval also carries approval {state, version, at}, before its content " +
                              "(by, item and url for a key with mcp_agent): state is draft, approved, changed_since_approval, " +
                              "built or changed_since_built, and in the changed states changed lists the requirement ids that " +
                              "differ from the approved text, when that text is available. " +
                              "Pass approved: true for the approved text instead of the current one: such an entry has " +
                              "approved: true, version (the approved version) and currentVersion (its approval member " +
                              "still describes the current text); to see what changed, diff " +
                              "those two versions (GET /api/diff/{page}?from={version}&to={currentVersion}). A page " +
                              "without an approval answers error not_approved, one whose approved version cannot be " +
                              "found unchanged approved_text_unavailable, and a wiki with attestations switched off " +
                              "attestations_off; none of these carries any text." )
                .inputSchema( new McpSchema.JsonSchema( "object", properties,
                        List.of( "slugs" ), null, null, null ) )
                .outputSchema( outputSchema )
                .annotations( READ_ONLY_ANNOTATIONS )
                .build();
    }

    @Override
    protected Gson gson() {
        return KnowledgeMcpUtils.GSON;
    }

    @Override
    protected McpSchema.CallToolResult doExecute( final Map< String, Object > arguments ) throws Exception {
        // Input validation. Canonical key is `slugs`; accept synonyms an agent may carry over from
        // other tools (e.g. admin MCP `pageNames`) so a reasonable call doesn't hard-fail.
        final List< ? > rawList = McpToolUtils.pageSlugs( arguments );
        final LinkedHashSet< String > slugs = rawList == null ? new LinkedHashSet<>() : dedupeSlugs( rawList );
        final String refusal = refusal( rawList, slugs, arguments );
        if ( refusal != null ) {
            return McpToolUtils.errorResult( KnowledgeMcpUtils.GSON, refusal );
        }
        final Object full = arguments.get( "full" );
        final Object approved = arguments.get( "approved" );

        final String heading = McpToolUtils.getString( arguments, "heading" );
        final String wantedHeading = heading == null || heading.isBlank() ? null : heading.strip();
        final List< PageFit.Read > reads = new ArrayList<>( slugs.size() );
        final Set< String > visible = slugs.stream().filter( viewGate::canView )
                .collect( Collectors.toCollection( LinkedHashSet::new ) );
        final ApprovedReads approvals = Boolean.TRUE.equals( approved ) ? ApprovedReads.of( attestations, visible ) : null;
        // One read for the whole batch, over the pages this caller may view.
        final Map< String, Map< String, Object > > marks = notices.bySlug( visible, visible );
        for ( final String slug : slugs ) {
            reads.add( readOne( slug, visible.contains( slug ), wantedHeading, approvals, marks.get( slug ) ) );
        }
        final Map< String, Object > answer = new LinkedHashMap<>();
        // One page asked for whole is a choice; a batch of them is a habit whose answer no client shows.
        final boolean whole = Boolean.TRUE.equals( full ) && reads.size() == 1;
        if ( !whole && PageFit.fit( reads ) ) {
            answer.put( "truncated", true );
            answer.put( "hint", PageFit.HINT );
        }
        answer.put( "pages", reads.stream().map( PageFit.Read::entry ).toList() );
        return McpToolUtils.jsonResult( KnowledgeMcpUtils.GSON, answer );
    }

    /** What is wrong with the arguments, in the words the caller reads, or null when nothing is. */
    private static String refusal( final List< ? > rawList, final Set< String > slugs,
                                   final Map< String, Object > arguments ) {
        if ( rawList == null || rawList.isEmpty() ) {
            return "a page-id list is required and must contain at least one entry (slugs)";
        }
        if ( rawList.size() > MAX_SLUGS ) {
            return "slugs exceeds cap of " + MAX_SLUGS + " entries";
        }
        if ( slugs.isEmpty() ) {
            return "slugs is required and must contain at least one entry";
        }
        for ( final String flag : List.of( "full", "approved" ) ) {
            final Object value = arguments.get( flag );
            if ( value != null && !( value instanceof Boolean ) ) {
                return flag + " must be true or false";
            }
        }
        return null;
    }

    /** Trims, drops nulls and blanks, and removes duplicates while keeping the caller's order. */
    private static LinkedHashSet< String > dedupeSlugs( final List< ? > rawList ) {
        final LinkedHashSet< String > slugs = new LinkedHashSet<>();
        for ( final Object o : rawList ) {
            if ( o == null ) continue;
            final String s = o.toString().trim();
            if ( !s.isEmpty() ) slugs.add( s );
        }
        return slugs;
    }

    /**
     * Reads one page into its result entry. A failure for one slug is data, never an exception: the
     * batch must still return the other pages. The entry key order (slug, content, error) is the
     * wire order clients see.
     */
    private PageFit.Read readOne( final String slug, final boolean visible, final String heading,
                                  final ApprovedReads approvals, final Map< String, Object > approval ) {
        final Map< String, Object > entry = new LinkedHashMap<>();
        entry.put( "slug", slug );
        // Guest view-ACL: a restricted page is hidden as not_found — indistinguishable from a
        // missing page — and its body is never read (see PageViewGate).
        if ( !visible ) {
            return failed( entry, "not_found" );
        }
        try {
            // getPageWithoutMetadata, not getPage: this is an existence check only — the body
            // comes from getPureText below. getPage() would additionally run the provider's
            // refreshMetadata(), parsing each page through the markup pipeline to populate
            // variables nothing here reads — up to 20 wasted parses per call.
            final Page page = pageManager.getPageWithoutMetadata( slug, PageProvider.LATEST_VERSION );
            if ( page == null ) {
                return failed( entry, "not_found" );
            }
            // Before the text, so that a changed page says so first (DPA-21).
            putIfPresent( entry, "approval", approval );
            final String stored;
            if ( approvals == null ) {
                stored = pageManager.getPureText( slug, PageProvider.LATEST_VERSION );
            } else {
                final ApprovedReads.Found found = approvals.read( pageManager, slug, page.getVersion(), entry );
                if ( found.error() != null ) {
                    return failed( entry, found.error() );
                }
                stored = found.text();
            }
            // No caller here may edit (see PageViewGate), so access-rule directives — which name people
            // by login — are never returned, nor are comments (read-only keys never write the text back).
            final String text = LiveFrontmatter.expandRawText( ReaderText.withoutComments(
                    AclDirectiveText.strip( stored ) ),
                    liveValues.get() );
            if ( heading == null || text == null ) {
                entry.put( "content", text == null ? "" : text );
            } else {
                putSection( entry, text, heading );
            }
            return new PageFit.Read( entry, text, heading );
        } catch ( final Exception e ) {
            LOG.warn( "read_pages: lookup failed for {}: {}", slug, e.getMessage() );
            return failed( entry, "internal_error" );
        }
    }

    private static void putIfPresent( final Map< String, Object > entry, final String key, final Object value ) {
        if ( value != null ) {
            entry.put( key, value );
        }
    }

    /** Fills {@code entry} with the section {@code heading} selects, or with {@code heading_not_found} and the page's headings. */
    private static void putSection( final Map< String, Object > entry, final String text, final String heading ) {
        final PageSections.Section section = PageSections.find( text, heading );
        if ( section == null ) {
            entry.put( "error", "heading_not_found" );
            entry.put( "headings", PageSections.titles( text ) );
            return;
        }
        entry.put( "heading", section.title() );
        if ( section.matches() > 1 ) {
            entry.put( "headingMatches", section.matches() );
        }
        entry.put( "content", section.markdown() );
    }

    /** Marks {@code entry} as a per-page failure (null content plus the error code) and counts it. */
    private PageFit.Read failed( final Map< String, Object > entry, final String error ) {
        entry.put( "content", null );
        entry.put( "error", error );
        if ( metrics != null ) metrics.recordPartialFailure( error );
        return new PageFit.Read( entry, null, null );
    }
}
