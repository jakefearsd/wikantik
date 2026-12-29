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
        assertFalse( text.contains( "totalMatched" ) );
        assertFalse( text.contains( "topChunkSimilarity" ) );
        assertTrue( text.contains( "\"derived\":false" ) );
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

    /** Keyword search filters by session inside the service, before the tool's gate sees a page. */
    @Test
    void anAgentSearchPassesItsOwnContextToTheService() {
        final ContextRetrievalService svc = mock( ContextRetrievalService.class );
        final com.wikantik.api.core.Context agent = mock( com.wikantik.api.core.Context.class );
        when( svc.retrieve( any( ContextQuery.class ), org.mockito.ArgumentMatchers.same( agent ) ) )
            .thenReturn( new RetrievalResult( "q", List.of(), 0 ) );

        new RetrieveContextTool( svc, PageViewGate.ALLOW_ALL, 0.55, 0.4, () -> agent ).execute( Map.of( "query", "q" ) );

        verify( svc ).retrieve( any( ContextQuery.class ), org.mockito.ArgumentMatchers.same( agent ) );
        verify( svc, org.mockito.Mockito.never() ).retrieve( any( ContextQuery.class ) );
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

    /** A service that returns the first {@code maxPages} of a fixed ranking, hidden pages included, like the real one. */
    private static ContextRetrievalService serviceRanking( final String... names ) {
        final ContextRetrievalService svc = mock( ContextRetrievalService.class );
        when( svc.retrieve( any( ContextQuery.class ) ) ).thenAnswer( inv -> {
            final int max = inv.< ContextQuery >getArgument( 0 ).maxPages();
            return new RetrievalResult( "q", java.util.Arrays.stream( names ).limit( max )
                .map( n -> pageNamed( n, 0.66 ) ).toList(), names.length, 0.66 );
        } );
        return svc;
    }

    private static List< String > names( final RetrieveContextTool tool, final int maxPages ) {
        final McpSchema.CallToolResult r = tool.execute( Map.of( "query", "q", "maxPages", maxPages ) );
        return com.google.gson.JsonParser.parseString( ( (McpSchema.TextContent) r.content().get( 0 ) ).text() ).getAsJsonObject()
            .getAsJsonArray( "pages" ).asList().stream().map( p -> p.getAsJsonObject().get( "name" ).getAsString() ).toList();
    }

    @Test
    void hiddenPagesDoNotUseUpThePlacesOfVisibleOnes() {
        final PageViewGate gate = slug -> !slug.startsWith( "H" );
        assertEquals( List.of( "A", "B" ), names( new RetrieveContextTool( serviceRanking( "H1", "H2", "A", "B", "C" ), gate ), 2 ) );
    }

    @Test
    void theRankingIsReadOnceWhenNothingIsHidden() {
        final ContextRetrievalService svc = serviceRanking( "A", "B", "C" );
        assertEquals( List.of( "A", "B" ), names( new RetrieveContextTool( svc ), 2 ) );
        verify( svc, org.mockito.Mockito.times( 1 ) ).retrieve( any( ContextQuery.class ) );
    }

    /** A page with {@code chunks} chunks of {@code chars} characters. */
    private static RetrievedPage pageWithText( final String name, final int chunks, final int chars ) {
        return new RetrievedPage( name, "https://wiki.example/" + name, 0.9, "Summary of " + name, "c", List.of(),
            java.util.stream.IntStream.range( 0, chunks )
                .mapToObj( i -> new RetrievedChunk( List.of( name, "Part " + i ), "t".repeat( chars ), 0.7, List.of() ) ).toList(),
            List.of(), "alice", new Date(), false );
    }

    private static String answerOver( final RetrievedPage... pages ) {
        final ContextRetrievalService svc = mock( ContextRetrievalService.class );
        when( svc.retrieve( any( ContextQuery.class ) ) ).thenReturn( new RetrievalResult( "q", List.of( pages ), pages.length, 0.7 ) );
        return ( (McpSchema.TextContent) new RetrieveContextTool( svc ).execute( Map.of( "query", "q", "maxPages", 20 ) )
            .content().get( 0 ) ).text();
    }

    @Test
    void anAnswerThatIsTooLargeKeepsEveryPageButOnlyTheBestPagesText() {
        final RetrievedPage[] pages = java.util.stream.IntStream.range( 0, 20 )
            .mapToObj( i -> pageWithText( "Page" + i, 5, 900 ) ).toArray( RetrievedPage[]::new );
        final String raw = answerOver( pages );
        assertTrue( raw.length() <= AnswerSize.MAX_CHARS, "answer of " + raw.length() );

        final com.google.gson.JsonObject answer = com.google.gson.JsonParser.parseString( raw ).getAsJsonObject();
        assertTrue( answer.get( "truncated" ).getAsBoolean() );
        assertTrue( answer.get( "hint" ).getAsString().contains( "read_pages" ) );
        final var out = answer.getAsJsonArray( "pages" );
        assertEquals( 20, out.size() );
        boolean omitted = false;
        for ( final var page : out ) {
            final var chunks = page.getAsJsonObject().getAsJsonArray( "contributingChunks" );
            assertEquals( 5, chunks.size(), "every chunk still names its section" );
            for ( final var c : chunks ) {
                assertTrue( c.getAsJsonObject().has( "headingPath" ) );
                final boolean without = !c.getAsJsonObject().has( "text" );
                assertTrue( without || !omitted, "no text below a page that lost its own" );
                omitted = without;
            }
        }
        assertTrue( omitted );
        assertTrue( out.get( 0 ).getAsJsonObject().getAsJsonArray( "contributingChunks" ).get( 0 ).getAsJsonObject().has( "text" ) );
    }

    @Test
    void anAnswerThatFitsCarriesNoTruncationMark() {
        final String raw = answerOver( pageWithText( "A", 3, 900 ), pageWithText( "B", 3, 900 ) );
        assertFalse( raw.contains( "truncated" ) || raw.contains( "hint" ), raw );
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

    private static RetrievedPage pageNamed( final String name, final double chunkScore ) {
        return new RetrievedPage( name, "https://wiki.example/" + name, 0.5, "s", "c", List.of( "t" ),
            List.of( new RetrievedChunk( List.of( name ), "body", chunkScore, List.of() ) ),
            List.of(), "alice", new Date(), false );
    }

    private static com.google.gson.JsonObject call( final RetrievalResult r, final PageViewGate gate ) {
        final ContextRetrievalService svc = mock( ContextRetrievalService.class );
        when( svc.retrieve( any( ContextQuery.class ) ) ).thenReturn( r );
        final McpSchema.CallToolResult result = new RetrieveContextTool( svc, gate ).execute( Map.of( "query", "q" ) );
        return com.google.gson.JsonParser.parseString( ( (McpSchema.TextContent) result.content().get( 0 ) ).text() ).getAsJsonObject();
    }

    @Test
    void structuredContentSerializesWithJackson() throws Exception {
        final ContextRetrievalService svc = mock( ContextRetrievalService.class );
        when( svc.retrieve( any( ContextQuery.class ) ) ).thenReturn(
            new RetrievalResult( "q", List.of( pageNamed( "A", 0.66 ) ), 1, 0.66 ) );
        final McpSchema.CallToolResult result = new RetrieveContextTool( svc ).execute( Map.of( "query", "q" ) );

        final com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        final com.fasterxml.jackson.databind.JsonNode node =
            mapper.readTree( mapper.writeValueAsString( result.structuredContent() ) );
        assertEquals( "A", node.at( "/pages/0/name" ).asText() );
        assertEquals( 1.0, node.at( "/pages/0/score" ).asDouble() );
        assertEquals( "strong", node.at( "/coverage/confidence" ).asText() );
    }

    @Test
    void execute_requestsDenseEvidence() {
        final ContextRetrievalService svc = mock( ContextRetrievalService.class );
        when( svc.retrieve( any( ContextQuery.class ) ) ).thenReturn( new RetrievalResult( "q", List.of(), 0 ) );
        new RetrieveContextTool( svc ).execute( Map.of( "query", "q" ) );
        final var captor = org.mockito.ArgumentCaptor.forClass( ContextQuery.class );
        verify( svc ).retrieve( captor.capture() );
        assertTrue( captor.getValue().requireDenseEvidence() );
    }

    @Test
    void scoresFallWithRank() {
        final com.google.gson.JsonObject r = call( new RetrievalResult( "q",
            List.of( pageNamed( "A", 0.66 ), pageNamed( "B", 0.5 ), pageNamed( "C", 0.4 ) ), 3, 0.66 ), PageViewGate.ALLOW_ALL );
        final List< Double > scores = new java.util.ArrayList<>();
        r.getAsJsonArray( "pages" ).forEach( e -> scores.add( e.getAsJsonObject().get( "score" ).getAsDouble() ) );
        assertEquals( List.of( 1.0, 0.5, 0.333 ), scores );
    }

    @Test
    void responseHasCoverageAndNoTotalMatched() {
        final com.google.gson.JsonObject r = call( new RetrievalResult( "q",
            List.of( pageNamed( "A", 0.66 ), pageNamed( "B", 0.5 ) ), 2, 0.66 ), PageViewGate.ALLOW_ALL );
        assertFalse( r.has( "totalMatched" ) );
        assertFalse( r.has( "topChunkSimilarity" ) );
        final com.google.gson.JsonObject cov = r.getAsJsonObject( "coverage" );
        assertEquals( "strong", cov.get( "confidence" ).getAsString() );
        assertEquals( 2, cov.get( "pageCount" ).getAsInt() );
        assertEquals( 0.66, cov.get( "topSimilarity" ).getAsDouble(), 1e-9 );
    }

    @Test
    void denseDownIsUnknown() {
        final com.google.gson.JsonObject cov = call( new RetrievalResult( "q",
            List.of( new RetrievedPage( "A", "u", 0.5, "s", "c", List.of(), List.of(), List.of(), "a", new Date(), false ) ),
            1, -1.0 ), PageViewGate.ALLOW_ALL ).getAsJsonObject( "coverage" );
        assertEquals( "unknown", cov.get( "confidence" ).getAsString() );
        assertEquals( -1.0, cov.get( "topSimilarity" ).getAsDouble(), 1e-9 );
    }

    @Test
    void noPagesIsWeak() {
        final com.google.gson.JsonObject cov = call( new RetrievalResult( "q", List.of(), 0, 0.2 ),
            PageViewGate.ALLOW_ALL ).getAsJsonObject( "coverage" );
        assertEquals( "weak", cov.get( "confidence" ).getAsString() );
        assertEquals( 0, cov.get( "pageCount" ).getAsInt() );
    }

    @Test
    void topSimilarityIgnoresPagesTheGateHides() {
        final PageViewGate gate = name -> !"Secret".equals( name );
        final com.google.gson.JsonObject cov = call( new RetrievalResult( "q",
            List.of( pageNamed( "Secret", 0.9 ), pageNamed( "Open", 0.3 ) ), 2, 0.9 ), gate ).getAsJsonObject( "coverage" );
        assertEquals( 0.3, cov.get( "topSimilarity" ).getAsDouble(), 1e-9 );
        assertEquals( "weak", cov.get( "confidence" ).getAsString() );
        assertEquals( 1, cov.get( "pageCount" ).getAsInt() );
    }

    @Test
    void confidenceBands() {
        assertEquals( "unknown", RetrieveContextTool.confidence( -1.0, 3, 0.55, 0.40 ) );
        assertEquals( "weak", RetrieveContextTool.confidence( 0.9, 0, 0.55, 0.40 ) );
        assertEquals( "weak", RetrieveContextTool.confidence( 0.39, 2, 0.55, 0.40 ) );
        assertEquals( "partial", RetrieveContextTool.confidence( 0.40, 2, 0.55, 0.40 ) );
        assertEquals( "strong", RetrieveContextTool.confidence( 0.55, 2, 0.55, 0.40 ) );
    }
}
