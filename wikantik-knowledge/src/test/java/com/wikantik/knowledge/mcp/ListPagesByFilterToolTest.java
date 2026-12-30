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

import com.wikantik.api.pagegraph.PageDescriptor;
import com.wikantik.api.pagegraph.PageType;
import com.wikantik.api.pagegraph.StructuralFilter;
import com.wikantik.api.pagegraph.StructuralIndexService;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ListPagesByFilterToolTest {

    @Test
    void forwards_filter_arguments_to_service() {
        final StructuralIndexService svc = mock( StructuralIndexService.class );
        when( svc.listPagesByFilter( any() ) ).thenReturn( List.of() );
        final ArgumentCaptor< StructuralFilter > cap = ArgumentCaptor.forClass( StructuralFilter.class );

        new ListPagesByFilterTool( svc ).execute( Map.of(
                "type", "article",
                "cluster", "wikantik-development",
                "tag", List.of( "retrieval" ),
                "limit", 5 ) );

        verify( svc ).listPagesByFilter( cap.capture() );
        final StructuralFilter f = cap.getValue();
        assertEquals( PageType.ARTICLE,       f.type().orElseThrow() );
        assertEquals( "wikantik-development", f.cluster().orElseThrow() );
        assertEquals( List.of( "retrieval" ),  f.tags() );
        assertEquals( 5,                       f.limit() );
    }

    @Test
    void returns_pages_as_json_payload() {
        final StructuralIndexService svc = mock( StructuralIndexService.class );
        when( svc.listPagesByFilter( any() ) ).thenReturn( List.of(
                new PageDescriptor( "01A", "X", "X", PageType.ARTICLE, null, List.of(),
                        "summary", Instant.EPOCH, false ) ) );

        final var result = new ListPagesByFilterTool( svc ).execute( Map.of() );
        assertFalse( result.isError() );
        final var content = ( McpSchema.TextContent ) result.content().get( 0 );
        assertTrue( content.text().contains( "\"slug\"" ) && content.text().contains( "X" ) );
    }

    @Test
    void name_returns_tool_name_constant() {
        final ListPagesByFilterTool tool = new ListPagesByFilterTool( mock( StructuralIndexService.class ) );
        assertEquals( "list_pages_by_filter", tool.name() );
        assertEquals( ListPagesByFilterTool.TOOL_NAME, tool.name() );
    }

    @SuppressWarnings( "unchecked" )
    @Test
    void definition_declares_filter_properties_and_output_schema() {
        final ListPagesByFilterTool tool = new ListPagesByFilterTool( mock( StructuralIndexService.class ) );
        final McpSchema.Tool definition = tool.definition();

        assertEquals( "list_pages_by_filter", definition.name() );
        assertTrue( definition.description().contains( "structural filter" ) );

        final Map< String, Object > props = ToolSchemas.properties( definition.inputSchema() );
        assertTrue( props.keySet().containsAll(
                List.of( "type", "cluster", "tag", "updated_since", "limit" ) ) );
        final Map< String, Object > tagProp = ( Map< String, Object > ) props.get( "tag" );
        assertEquals( "array", tagProp.get( "type" ) );

        assertEquals( "object", definition.outputSchema().get( "type" ) );
        assertTrue( definition.annotations().readOnlyHint() );
    }

    @Test
    void coerces_single_string_tag_argument_into_a_singleton_list() {
        final StructuralIndexService svc = mock( StructuralIndexService.class );
        when( svc.listPagesByFilter( any() ) ).thenReturn( List.of() );
        final ArgumentCaptor< StructuralFilter > cap = ArgumentCaptor.forClass( StructuralFilter.class );

        new ListPagesByFilterTool( svc ).execute( Map.of( "tag", "retrieval" ) );

        verify( svc ).listPagesByFilter( cap.capture() );
        assertEquals( List.of( "retrieval" ), cap.getValue().tags() );
    }

    @Test
    void execute_returnsErrorResult_whenUpdatedSinceIsUnparseable() {
        final StructuralIndexService svc = mock( StructuralIndexService.class );

        final var result = new ListPagesByFilterTool( svc )
                .execute( Map.of( "updated_since", "not-an-instant" ) );

        assertTrue( result.isError() );
        verify( svc, never() ).listPagesByFilter( any() );
        final String text = ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text();
        assertFalse( text.isBlank() );
    }

    @Test
    void execute_returnsErrorResult_whenServiceThrows() {
        final StructuralIndexService svc = mock( StructuralIndexService.class );
        when( svc.listPagesByFilter( any() ) ).thenThrow( new RuntimeException( "index unavailable" ) );

        final var result = new ListPagesByFilterTool( svc ).execute( Map.of() );

        assertTrue( result.isError() );
        final String text = ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text();
        assertTrue( text.contains( "index unavailable" ) );
    }

    @Test
    void restrictedPageFilteredForGuest() {
        final StructuralIndexService svc = mock( StructuralIndexService.class );
        when( svc.listPagesByFilter( any() ) ).thenReturn( List.of(
                new PageDescriptor( "01SEC", "Secret", "Secret Page", PageType.ARTICLE, null,
                        List.of(), "TOP SECRET SUMMARY", Instant.EPOCH, false ),
                new PageDescriptor( "01PUB", "Public", "Public Page", PageType.ARTICLE, null,
                        List.of(), "public summary", Instant.EPOCH, false ) ) );

        final PageViewGate gate = slug -> !"Secret".equals( slug );
        final var result = new ListPagesByFilterTool( svc, gate ).execute( Map.of() );

        assertFalse( result.isError() );
        final String text = ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text();
        assertFalse( text.contains( "TOP SECRET SUMMARY" ),
                "restricted page content must not leak through list_pages_by_filter" );
        assertTrue( text.contains( "Public" ),
                "non-restricted pages must still appear" );
    }

    /** E10: an unknown or blank type must not fall through to the UNKNOWN-typed pages. */
    @Test
    void an_unknown_or_blank_type_is_a_validation_error() {
        final StructuralIndexService svc = mock( StructuralIndexService.class );
        when( svc.listPagesByFilter( any() ) ).thenReturn( List.of() );
        for ( final String bad : new String[] { "nonexistenttype", "", " ", "\u0000", "unknown" } ) {
            final var result = new ListPagesByFilterTool( svc ).execute( Map.of( "type", bad ) );
            assertTrue( result.isError(), "type '" + bad + "'" );
            assertTrue( ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text().contains( "runbook" ) );
        }
        verifyNoInteractions( svc );
    }

    /** A service over {@code all} (ordered by canonical id) that honours limit and cursor like the real projection. */
    private static StructuralIndexService serviceOver( final List< PageDescriptor > all ) {
        final StructuralIndexService svc = mock( StructuralIndexService.class );
        when( svc.listPagesByFilter( any() ) ).thenAnswer( inv -> {
            final StructuralFilter f = inv.getArgument( 0 );
            return all.stream()
                    .filter( p -> f.cursor().map( c -> p.canonicalId().compareTo( c ) > 0 ).orElse( true ) )
                    .limit( f.limit() ).toList();
        } );
        return svc;
    }

    private static List< PageDescriptor > pages( final String... slugs ) {
        final List< PageDescriptor > out = new java.util.ArrayList<>();
        for ( int i = 0; i < slugs.length; i++ ) {
            out.add( new PageDescriptor( "01ID" + i, slugs[ i ], slugs[ i ], PageType.ARTICLE, null,
                    List.of(), "s", Instant.EPOCH, false ) );
        }
        return out;
    }

    @SuppressWarnings( "unchecked" )
    private static List< String > slugs( final McpSchema.CallToolResult result ) {
        final String text = ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text();
        final Map< String, Object > m = new com.google.gson.Gson().fromJson( text, Map.class );
        return ( ( List< Map< String, Object > > ) m.get( "pages" ) ).stream().map( p -> ( String ) p.get( "slug" ) ).toList();
    }

    /** The limit counts pages the caller may see: hidden pages must not use up its slots. */
    @Test
    void hiddenPagesDoNotUseUpTheLimit() {
        final StructuralIndexService svc = serviceOver( pages( "H1", "H2", "H3", "A", "B", "C" ) );
        final PageViewGate gate = slug -> !slug.startsWith( "H" );
        final var result = new ListPagesByFilterTool( svc, gate ).execute( Map.of( "limit", 2 ) );
        assertEquals( List.of( "A", "B" ), slugs( result ) );
    }

    /** Paging by the last returned page's id neither skips nor repeats a visible page. */
    @Test
    void pagingWithCursorSkipsAndRepeatsNothing() {
        final StructuralIndexService svc = serviceOver( pages( "A", "H1", "B", "H2", "H3", "C", "D" ) );
        final PageViewGate gate = slug -> !slug.startsWith( "H" );
        final ListPagesByFilterTool tool = new ListPagesByFilterTool( svc, gate );
        final List< String > seen = new java.util.ArrayList<>();
        String cursor = null;
        for ( int guard = 0; guard < 10; guard++ ) {
            final Map< String, Object > args = new java.util.HashMap<>();
            args.put( "limit", 2 );
            if ( cursor != null ) {
                args.put( "cursor", cursor );
            }
            final List< String > page = slugs( tool.execute( args ) );
            if ( page.isEmpty() ) {
                break;
            }
            seen.addAll( page );
            cursor = "01ID" + List.of( "A", "H1", "B", "H2", "H3", "C", "D" ).indexOf( page.get( page.size() - 1 ) );
        }
        assertEquals( List.of( "A", "B", "C", "D" ), seen );
    }

    private static com.google.gson.JsonObject body( final McpSchema.CallToolResult result ) {
        return com.google.gson.JsonParser.parseString( ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text() ).getAsJsonObject();
    }

    /** A list cut at the limit must say so, or the caller takes it for the whole answer. */
    @Test
    void aListCutAtTheLimitSaysSoAndNamesTheNextCursor() {
        final ListPagesByFilterTool tool = new ListPagesByFilterTool( serviceOver( pages( "A", "B", "C" ) ) );
        final var first = body( tool.execute( Map.of( "limit", 2 ) ) );
        assertEquals( 2, first.get( "count" ).getAsInt() );
        assertTrue( first.get( "truncated" ).getAsBoolean() );
        assertEquals( "01ID1", first.get( "nextCursor" ).getAsString() );

        final var rest = tool.execute( Map.of( "limit", 2, "cursor", "01ID1" ) );
        assertEquals( List.of( "C" ), slugs( rest ) );
        assertFalse( body( rest ).has( "truncated" ) || body( rest ).has( "nextCursor" ) );
    }

    @Test
    void aCompleteListAndOneWithOnlyHiddenPagesLeftAreNotMarked() {
        final StructuralIndexService svc = serviceOver( pages( "A", "B", "H1", "H2", "H3" ) );
        assertFalse( body( new ListPagesByFilterTool( serviceOver( pages( "A", "B" ) ) ).execute( Map.of( "limit", 2 ) ) ).has( "truncated" ) );
        final var gated = body( new ListPagesByFilterTool( svc, slug -> !slug.startsWith( "H" ) ).execute( Map.of( "limit", 2 ) ) );
        assertEquals( 2, gated.get( "count" ).getAsInt() );
        assertFalse( gated.has( "truncated" ), "the mark would tell the caller that hidden pages exist" );
    }

    /** {@code n} pages whose descriptors take about {@code summaryChars} characters each. */
    private static List< PageDescriptor > longPages( final int n, final int summaryChars ) {
        final List< PageDescriptor > out = new java.util.ArrayList<>();
        for ( int i = 0; i < n; i++ ) {
            out.add( new PageDescriptor( String.format( "01ID%04d", i ), "Page" + i, "Page " + i, PageType.ARTICLE, null,
                    List.of(), "s".repeat( summaryChars ), Instant.EPOCH, false ) );
        }
        return out;
    }

    private static String text( final McpSchema.CallToolResult result ) {
        return ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text();
    }

    /** An answer above the size a client still shows never reaches the agent: the list is cut there, and paging gets the rest. */
    @Test
    void aListTooLargeForOneAnswerIsCutAndPagingReturnsEveryPageOnce() {
        final List< PageDescriptor > all = longPages( 300, 400 );
        final ListPagesByFilterTool tool = new ListPagesByFilterTool( serviceOver( all ) );
        final List< String > seen = new java.util.ArrayList<>();
        final Map< String, Object > args = new java.util.HashMap<>( Map.of( "limit", 1000 ) );
        int calls = 0;
        while ( calls++ < 20 ) {
            final McpSchema.CallToolResult result = tool.execute( args );
            assertTrue( text( result ).length() <= AnswerSize.MAX_CHARS, "answer of " + text( result ).length() );
            seen.addAll( slugs( result ) );
            assertEquals( slugs( result ).size(), body( result ).get( "count" ).getAsInt() );
            if ( !body( result ).has( "nextCursor" ) ) {
                assertFalse( body( result ).has( "truncated" ) );
                break;
            }
            assertTrue( body( result ).get( "truncated" ).getAsBoolean() );
            assertTrue( text( result ).length() > AnswerSize.MAX_CHARS - 1_000, "room for another page was left unused" );
            args.put( "cursor", body( result ).get( "nextCursor" ).getAsString() );
        }
        assertEquals( all.stream().map( PageDescriptor::slug ).toList(), seen );
    }

    /** One huge descriptor must not stop the paging. */
    @Test
    void aPageLargerThanAnAnswerIsStillReturnedAlone() {
        final List< PageDescriptor > all = new java.util.ArrayList<>( longPages( 1, AnswerSize.MAX_CHARS + 10 ) );
        all.add( new PageDescriptor( "01ZZ", "Last", "Last", PageType.ARTICLE, null, List.of(), "s", Instant.EPOCH, false ) );
        final ListPagesByFilterTool tool = new ListPagesByFilterTool( serviceOver( all ) );
        final var first = tool.execute( Map.of() );
        assertEquals( List.of( "Page0" ), slugs( first ) );
        assertEquals( List.of( "Last" ), slugs( tool.execute( Map.of( "cursor", body( first ).get( "nextCursor" ).getAsString() ) ) ) );
    }

    /** The mark of a list cut for its size counts visible pages only, as the one for the limit does. */
    @Test
    void aSizeCutWithOnlyHiddenPagesLeftIsNotMarked() {
        final List< PageDescriptor > all = longPages( 300, 400 );
        final PageViewGate gate = slug -> Integer.parseInt( slug.substring( 4 ) ) < 50;
        final var result = body( new ListPagesByFilterTool( serviceOver( all ), gate ).execute( Map.of( "limit", 1000 ) ) );
        assertEquals( 50, result.get( "count" ).getAsInt() );
        assertFalse( result.has( "truncated" ), "the mark would tell the caller that hidden pages exist" );
    }

    @Test
    void theCursorIsDeclared() {
        assertTrue( ToolSchemas.properties( new ListPagesByFilterTool( mock( StructuralIndexService.class ) )
                .definition().inputSchema() ).containsKey( "cursor" ) );
    }
}
