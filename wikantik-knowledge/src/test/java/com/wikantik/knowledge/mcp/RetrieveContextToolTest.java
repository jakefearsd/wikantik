package com.wikantik.knowledge.mcp;

import com.wikantik.api.knowledge.ContextQuery;
import com.wikantik.api.knowledge.ContextRetrievalService;
import com.wikantik.api.knowledge.RelatedPage;
import com.wikantik.api.knowledge.RetrievalResult;
import com.wikantik.api.knowledge.RetrievedChunk;
import com.wikantik.api.knowledge.RetrievedPage;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class RetrieveContextToolTest {

    @Test
    void name_isRetrieveContext() {
        final RetrieveContextTool t = new RetrieveContextTool( mock( ContextRetrievalService.class ) );
        assertEquals( "retrieve_context", t.name() );
    }

    @Test
    void definition_requiresQuery() {
        final RetrieveContextTool t = new RetrieveContextTool( mock( ContextRetrievalService.class ) );
        final McpSchema.Tool def = t.definition();
        assertEquals( "retrieve_context", def.name() );
        assertTrue( ToolSchemas.required( def.inputSchema() ).contains( "query" ) );
    }

    @Test
    void execute_returnsShapedJson() {
        final ContextRetrievalService svc = mock( ContextRetrievalService.class );
        when( svc.retrieve( any( ContextQuery.class ) ) ).thenReturn(
            new RetrievalResult( "search query", List.of( new RetrievedPage(
                "Alpha", "https://wiki.example/Alpha", 0.87, "alpha summary",
                "search", List.of( "retrieval" ),
                List.of( new RetrievedChunk(
                    List.of( "Alpha", "Intro" ), "alpha body", 0.9, List.of() ) ),
                List.of( new RelatedPage( "Beta", "similarity 0.75" ) ),
                "alice", new Date(), false ) ), 3 ) );

        final RetrieveContextTool t = new RetrieveContextTool( svc );
        final McpSchema.CallToolResult result = t.execute( Map.of( "query", "search query" ) );

        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertTrue( text.contains( "\"query\":\"search query\"" ) );
        assertTrue( text.contains( "\"name\":\"Alpha\"" ) );
        assertTrue( text.contains( "\"summary\":\"alpha summary\"" ) );
        assertTrue( text.contains( "\"cluster\":\"search\"" ) );
        assertTrue( text.contains( "\"contributingChunks\"" ) );
        assertTrue( text.contains( "\"headingPath\"" ) );
        assertTrue( text.contains( "\"alpha body\"" ) );
        assertTrue( text.contains( "\"relatedPages\"" ) );
        assertTrue( text.contains( "\"Beta\"" ) );
        assertTrue( text.contains( "\"totalMatched\":3" ) );
    }

    @Test
    void execute_passesFiltersToService() {
        final ContextRetrievalService svc = mock( ContextRetrievalService.class );
        when( svc.retrieve( any( ContextQuery.class ) ) )
            .thenReturn( new RetrievalResult( "q", List.of(), 0 ) );

        final RetrieveContextTool t = new RetrieveContextTool( svc );
        t.execute( Map.of(
            "query", "q",
            "maxPages", 3,
            "chunksPerPage", 2,
            "filters", Map.of( "cluster", "search", "tags", List.of( "retrieval" ) ) ) );

        final var captor = org.mockito.ArgumentCaptor.forClass( ContextQuery.class );
        verify( svc ).retrieve( captor.capture() );
        final ContextQuery q = captor.getValue();
        assertEquals( "q", q.query() );
        assertEquals( 3, q.maxPages() );
        assertEquals( 2, q.chunksPerPage() );
        assertEquals( "search", q.filter().cluster() );
        assertEquals( List.of( "retrieval" ), q.filter().tags() );
    }

    @Test
    void execute_returnsErrorOnBlankQuery() {
        final RetrieveContextTool t = new RetrieveContextTool( mock( ContextRetrievalService.class ) );
        final McpSchema.CallToolResult result = t.execute( Map.of( "query", "" ) );
        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertTrue( text.contains( "error" ) );
    }

    @Test
    void execute_returnsErrorOnRuntimeExceptionFromService() {
        final ContextRetrievalService svc = mock( ContextRetrievalService.class );
        when( svc.retrieve( any( ContextQuery.class ) ) )
            .thenThrow( new RuntimeException( "DB offline" ) );
        final RetrieveContextTool t = new RetrieveContextTool( svc );
        final McpSchema.CallToolResult result = t.execute( Map.of( "query", "anything" ) );
        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertTrue( text.contains( "DB offline" ),
            "runtime error should surface in the error payload" );
    }

    @Test
    void execute_rejectsInvalidIsoInstantInFilter() {
        final ContextRetrievalService svc = mock( ContextRetrievalService.class );
        final RetrieveContextTool t = new RetrieveContextTool( svc );
        final McpSchema.CallToolResult result = t.execute( Map.of(
            "query", "q",
            "filters", Map.of( "modifiedAfter", "not-a-date" ) ) );
        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertTrue( text.toLowerCase().contains( "invalid iso-8601 instant" ),
            "bad ISO-8601 should surface as error text" );
    }

    @Test
    void restrictedPageFilteredForGuest() {
        final ContextRetrievalService svc = mock( ContextRetrievalService.class );
        when( svc.retrieve( any( ContextQuery.class ) ) ).thenReturn(
            new RetrievalResult( "q", List.of( new RetrievedPage(
                "Secret", "https://wiki.example/Secret", 0.99, "TOP SECRET SUMMARY",
                "classified", List.of(),
                List.of(), List.of(), "alice", new Date(), false ) ), 1 ) );

        final PageViewGate gate = slug -> !"Secret".equals( slug );
        final RetrieveContextTool t = new RetrieveContextTool( svc, gate );
        final McpSchema.CallToolResult result = t.execute( Map.of( "query", "q" ) );

        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertFalse( text.contains( "TOP SECRET SUMMARY" ),
                "restricted page content must not leak through retrieve_context" );
        assertFalse( text.contains( "\"Secret\"" ),
                "restricted page name must not appear in retrieve_context output" );
    }

    @Test
    void execute_dropsRestrictedRelatedPages() {
        final ContextRetrievalService svc = mock( ContextRetrievalService.class );
        when( svc.retrieve( any( ContextQuery.class ) ) ).thenReturn(
            new RetrievalResult( "q", List.of( new RetrievedPage(
                "Alpha", "u", 0.8, "s", null, List.of(), List.of(),
                List.of( new RelatedPage( "Secret", "similar content (0.90)" ),
                         new RelatedPage( "Beta", "similar content (0.80)" ) ),
                "alice", new Date(), false ) ), 1 ) );

        final PageViewGate gate = slug -> !"Secret".equals( slug );
        final McpSchema.CallToolResult result =
            new RetrieveContextTool( svc, gate ).execute( Map.of( "query", "q" ) );

        final String text = ( (McpSchema.TextContent) result.content().get( 0 ) ).text();
        assertFalse( text.contains( "Secret" ), "restricted related page leaked: " + text );
        assertTrue( text.contains( "\"Beta\"" ) );
    }

    /** E18: a malformed or unknown filter fails closed with a validation error instead of being ignored. */
    @Test
    void execute_aMalformedOrUnknownFilterFailsClosed() {
        final ContextRetrievalService svc = mock( ContextRetrievalService.class );
        final RetrieveContextTool t = new RetrieveContextTool( svc );
        final java.util.List< Object > bad = new java.util.ArrayList<>();
        bad.add( Map.of( "tags", "x" ) );
        bad.add( Map.of( "cluster", 5 ) );
        bad.add( Map.of( "bogus", 1 ) );
        bad.add( Map.of( "modifiedAfter", 5 ) );
        bad.add( Map.of( "tags", java.util.Arrays.asList( (Object) null ) ) );
        bad.add( "cluster=x" );
        for ( final Object f : bad ) {
            final McpSchema.CallToolResult result = t.execute( Map.of( "query", "q", "filters", f ) );
            assertTrue( result.isError(), "filters " + f );
        }
        verifyNoInteractions( svc );
    }
}
