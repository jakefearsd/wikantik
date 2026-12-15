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
import com.wikantik.api.managers.PageManager;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class McpToolUtilsTest {

    private static String textOf( final McpSchema.CallToolResult result ) {
        return ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text();
    }

    // --- jsonResult / errorResult -------------------------------------------------

    @Test
    void jsonResultSetsContentAndStructuredContent() {
        final Map< String, Object > data = Map.of( "a", 1 );
        final McpSchema.CallToolResult result = McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, data );

        assertFalse( Boolean.TRUE.equals( result.isError() ) );
        assertEquals( data, result.structuredContent() );
        assertTrue( textOf( result ).contains( "\"a\":1" ) );
    }

    @Test
    void aGsonTreeBecomesPlainJavaValuesInTheStructuredContent() {
        // The SDK serialises structuredContent with Jackson, which cannot write a Gson JsonElement.
        final com.google.gson.JsonObject data = new com.google.gson.JsonObject();
        data.addProperty( "n", 7 );
        data.addProperty( "x", 1.5 );
        data.addProperty( "flag", true );
        data.add( "none", com.google.gson.JsonNull.INSTANCE );
        final com.google.gson.JsonArray list = new com.google.gson.JsonArray();
        list.add( "a" );
        data.add( "list", list );

        final McpSchema.CallToolResult result = McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, data );

        final Map< ?, ? > structured = ( Map< ?, ? > ) result.structuredContent();
        assertEquals( 7L, structured.get( "n" ) );
        assertEquals( 1.5, structured.get( "x" ) );
        assertEquals( Boolean.TRUE, structured.get( "flag" ) );
        assertTrue( structured.containsKey( "none" ) );
        assertEquals( java.util.List.of( "a" ), structured.get( "list" ) );
        assertTrue( textOf( result ).contains( "\"n\":7" ) );
    }

    @Test
    void errorResultSetsIsErrorAndMessage() {
        final McpSchema.CallToolResult result = McpToolUtils.errorResult( McpToolUtils.SHARED_GSON, "boom" );

        assertTrue( result.isError() );
        assertTrue( textOf( result ).contains( "boom" ) );
        assertEquals( "boom", ( ( Map< ?, ? > ) result.structuredContent() ).get( "error" ) );
    }

    @Test
    void errorResultWithSuggestionIncludesBothFields() {
        final McpSchema.CallToolResult result =
                McpToolUtils.errorResult( McpToolUtils.SHARED_GSON, "boom", "try again" );

        assertTrue( result.isError() );
        final Map< ?, ? > body = ( Map< ?, ? > ) result.structuredContent();
        assertEquals( "boom", body.get( "error" ) );
        assertEquals( "try again", body.get( "suggestion" ) );
    }

    // --- sanitizeErrorMessage -------------------------------------------------------

    @Test
    void sanitizeErrorMessageHandlesNullAndEmpty() {
        assertEquals( "internal error (see server log)", McpToolUtils.sanitizeErrorMessage( null ) );
        assertEquals( "internal error (see server log)", McpToolUtils.sanitizeErrorMessage( "" ) );
    }

    @Test
    void sanitizeErrorMessageStripsStackFrames() {
        final String raw = "boom at com.wikantik.Foo.bar(Foo.java:123)";
        assertEquals( "boom", McpToolUtils.sanitizeErrorMessage( raw ) );
    }

    @Test
    void sanitizeErrorMessageStripsExceptionClassNames() {
        final String raw = "java.lang.RuntimeException: something bad happened";
        final String sanitized = McpToolUtils.sanitizeErrorMessage( raw );
        assertFalse( sanitized.contains( "java.lang.RuntimeException" ) );
        assertTrue( sanitized.contains( "error" ) );
    }

    @Test
    void sanitizeErrorMessageStripsJdbcUrls() {
        final String raw = "connection failed jdbc:postgresql://localhost:5432/wikantik user error";
        final String sanitized = McpToolUtils.sanitizeErrorMessage( raw );
        assertFalse( sanitized.contains( "jdbc:postgresql" ) );
        assertTrue( sanitized.contains( "[jdbc-url]" ) );
    }

    @Test
    void sanitizeErrorMessageCollapsesWhitespace() {
        assertEquals( "a b", McpToolUtils.sanitizeErrorMessage( "a   \n\t  b" ) );
    }

    @Test
    void sanitizeErrorMessageFallsBackWhenStrippedToEmpty() {
        // A pure stack-frame fragment collapses to whitespace after stripping.
        final String raw = "  at com.wikantik.Foo.bar(Foo.java:1)  ";
        assertEquals( "internal error (see server log)", McpToolUtils.sanitizeErrorMessage( raw ) );
    }

    // --- normalizeVersion / formatTimestamp -----------------------------------------

    @Test
    void normalizeVersionClampsToOne() {
        assertEquals( 1, McpToolUtils.normalizeVersion( -1 ) );
        assertEquals( 1, McpToolUtils.normalizeVersion( 0 ) );
        assertEquals( 5, McpToolUtils.normalizeVersion( 5 ) );
    }

    @Test
    void formatTimestampReturnsNullForNullDate() {
        assertNull( McpToolUtils.formatTimestamp( null ) );
    }

    @Test
    void formatTimestampReturnsIsoInstant() {
        final Date date = new Date( 0L );
        assertEquals( "1970-01-01T00:00:00Z", McpToolUtils.formatTimestamp( date ) );
    }

    // --- string/int/boolean argument accessors --------------------------------------

    @Test
    void getStringReturnsNullWhenAbsent() {
        assertNull( McpToolUtils.getString( Map.of(), "missing" ) );
    }

    @Test
    void getStringReturnsValueWhenPresent() {
        assertEquals( "hi", McpToolUtils.getString( Map.of( "k", "hi" ), "k" ) );
    }

    @Test
    void getStringWithDefaultFallsBackWhenAbsent() {
        assertEquals( "dflt", McpToolUtils.getString( Map.of(), "k", "dflt" ) );
    }

    @Test
    void getStringAnyReturnsFirstNonBlankMatch() {
        final Map< String, Object > args = new HashMap<>();
        args.put( "slug", "  " );
        args.put( "id", "real-id" );
        assertEquals( "real-id", McpToolUtils.getStringAny( args, "slug", "id" ) );
    }

    @Test
    void getStringAnyReturnsNullWhenNoKeyMatches() {
        assertNull( McpToolUtils.getStringAny( Map.of(), "slug", "id" ) );
    }

    @Test
    void pageSlugOnlyAcceptsSlugKeyNotLegacyPageNameAlias() {
        // D13/retirement: pageName must NOT be accepted as an alias for slug.
        final Map< String, Object > args = new HashMap<>();
        args.put( "pageName", "LegacyAliasPage" );
        assertNull( McpToolUtils.pageSlug( args ), "pageName must not be accepted as a slug alias" );

        args.put( "slug", "RealSlug" );
        assertEquals( "RealSlug", McpToolUtils.pageSlug( args ) );
    }

    @Test
    void pageSlugsOnlyAcceptsSlugsKey() {
        final Map< String, Object > args = new HashMap<>();
        args.put( "names", List.of( "A", "B" ) ); // legacy-shaped key, must be ignored
        assertNull( McpToolUtils.pageSlugs( args ) );

        args.put( "slugs", List.of( "A", "B" ) );
        assertEquals( List.of( "A", "B" ), McpToolUtils.pageSlugs( args ) );
    }

    @Test
    void firstListArgReturnsNullWhenArgsNull() {
        assertNull( McpToolUtils.firstListArg( null, "k" ) );
    }

    @Test
    void firstListArgSkipsNonListValues() {
        final Map< String, Object > args = new HashMap<>();
        args.put( "k1", "not-a-list" );
        args.put( "k2", List.of( 1, 2 ) );
        assertEquals( List.of( 1, 2 ), McpToolUtils.firstListArg( args, "k1", "k2" ) );
    }

    @Test
    void getIntReturnsDefaultWhenAbsentOrNonNumeric() {
        assertEquals( 7, McpToolUtils.getInt( Map.of(), "k", 7 ) );
        final Map< String, Object > args = new HashMap<>();
        args.put( "k", "not-a-number" );
        assertEquals( 7, McpToolUtils.getInt( args, "k", 7 ) );
    }

    @Test
    void getIntCoercesNumberTypes() {
        assertEquals( 42, McpToolUtils.getInt( Map.of( "k", 42.9 ), "k", 0 ) );
        assertEquals( 42, McpToolUtils.getInt( Map.of( "k", 42L ), "k", 0 ) );
    }

    @Test
    void getBooleanIsFalseUnlessExplicitlyTrue() {
        assertFalse( McpToolUtils.getBoolean( Map.of(), "k" ) );
        assertFalse( McpToolUtils.getBoolean( Map.of( "k", "true" ), "k" ) ); // string, not Boolean
        assertTrue( McpToolUtils.getBoolean( Map.of( "k", Boolean.TRUE ), "k" ) );
    }

    // --- paginate --------------------------------------------------------------------

    @Test
    void paginateSlicesAndReportsHasMore() {
        final List< Integer > all = List.of( 1, 2, 3, 4, 5 );
        final Map< String, Object > args = new HashMap<>();
        args.put( "limit", 2 );
        args.put( "offset", 1 );

        final Map< String, Object > page = McpToolUtils.paginate( "items", all, args, 10 );

        assertEquals( List.of( 2, 3 ), page.get( "items" ) );
        assertEquals( 5, page.get( "count" ) );
        assertEquals( 2, page.get( "returned" ) );
        assertEquals( 1, page.get( "offset" ) );
        assertEquals( 2, page.get( "limit" ) );
        assertEquals( true, page.get( "hasMore" ) );
    }

    @Test
    void paginateUsesDefaultLimitAndClampsNegativeOffset() {
        final List< Integer > all = List.of( 1, 2, 3 );
        final Map< String, Object > args = new HashMap<>();
        args.put( "offset", -5 );

        final Map< String, Object > page = McpToolUtils.paginate( "items", all, args, 2 );

        assertEquals( 0, page.get( "offset" ) );
        assertEquals( 2, page.get( "limit" ) );
        assertEquals( List.of( 1, 2 ), page.get( "items" ) );
        assertEquals( true, page.get( "hasMore" ) );
    }

    @Test
    void paginateReportsNoMoreWhenOffsetBeyondEnd() {
        final List< Integer > all = List.of( 1, 2 );
        final Map< String, Object > args = new HashMap<>();
        args.put( "offset", 50 );

        final Map< String, Object > page = McpToolUtils.paginate( "items", all, args, 10 );

        assertTrue( ( ( List< ? > ) page.get( "items" ) ).isEmpty() );
        assertEquals( false, page.get( "hasMore" ) );
    }

    // --- stringOrNull / parseUuid / castStringKey -------------------------------------

    @Test
    void stringOrNullDelegatesToToString() {
        assertNull( McpToolUtils.stringOrNull( null ) );
        assertEquals( "42", McpToolUtils.stringOrNull( 42 ) );
    }

    @Test
    void parseUuidParsesValidUuidRegardlessOfSourceType() {
        final UUID id = UUID.randomUUID();
        assertEquals( id, McpToolUtils.parseUuid( id.toString() ) );
    }

    @Test
    void parseUuidReturnsNullOnNullOrInvalid() {
        assertNull( McpToolUtils.parseUuid( null ) );
        assertNull( McpToolUtils.parseUuid( "not-a-uuid" ) );
    }

    @Test
    void castStringKeyReturnsSameMapInstance() {
        final Map< String, Object > src = Map.of( "a", "b" );
        assertEquals( src, McpToolUtils.castStringKey( src ) );
    }

    // --- checkForSerializedResponse -------------------------------------------------------

    @Test
    void checkForSerializedResponseReturnsNullForPlainMarkdown() {
        assertNull( McpToolUtils.checkForSerializedResponse( "# Just a heading\n\nSome body text." ) );
    }

    @Test
    void checkForSerializedResponseReturnsNullForShortContent() {
        assertNull( McpToolUtils.checkForSerializedResponse( "{\"exists\":true}" ) );
    }

    @Test
    void checkForSerializedResponseDetectsReadPageJsonEcho() {
        final String fakeJson = "{\"exists\":true,\"pageName\":\"Foo\",\"content\":\"body text here\"}";
        final McpSchema.CallToolResult result = McpToolUtils.checkForSerializedResponse( fakeJson );
        assertTrue( result != null && result.isError() );
        assertTrue( textOf( result ).contains( "serialized JSON response" ) );
    }

    @Test
    void checkForSerializedResponseReturnsNullForNullContent() {
        assertNull( McpToolUtils.checkForSerializedResponse( null ) );
    }

    // --- computeContentHash ----------------------------------------------------------------

    @Test
    void computeContentHashIsDeterministicSha256() {
        assertEquals( "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                McpToolUtils.computeContentHash( "" ) );
        assertEquals( McpToolUtils.computeContentHash( "hello" ), McpToolUtils.computeContentHash( "hello" ) );
    }

    // --- checkVersionOrHash ----------------------------------------------------------------

    @Test
    void checkVersionOrHashReturnsNullWhenNoExpectationsGiven() {
        final PageManager pm = mock( PageManager.class );
        assertNull( McpToolUtils.checkVersionOrHash( pm, "Page", 0, null, McpToolUtils.SHARED_GSON ) );
    }

    @Test
    void checkVersionOrHashReturnsNullWhenPageDoesNotExist() {
        final PageManager pm = mock( PageManager.class );
        when( pm.getPage( "New" ) ).thenReturn( null );
        assertNull( McpToolUtils.checkVersionOrHash( pm, "New", 3, null, McpToolUtils.SHARED_GSON ) );
    }

    @Test
    void checkVersionOrHashDetectsVersionConflict() {
        final PageManager pm = mock( PageManager.class );
        final Page page = mock( Page.class );
        when( page.getVersion() ).thenReturn( 5 );
        when( pm.getPage( "Existing" ) ).thenReturn( page );

        final McpSchema.CallToolResult result =
                McpToolUtils.checkVersionOrHash( pm, "Existing", 3, null, McpToolUtils.SHARED_GSON );

        assertTrue( result != null && result.isError() );
        assertTrue( textOf( result ).contains( "Version conflict" ) );
    }

    @Test
    void checkVersionOrHashPassesWhenVersionMatches() {
        final PageManager pm = mock( PageManager.class );
        final Page page = mock( Page.class );
        when( page.getVersion() ).thenReturn( 3 );
        when( pm.getPage( "Existing" ) ).thenReturn( page );

        assertNull( McpToolUtils.checkVersionOrHash( pm, "Existing", 3, null, McpToolUtils.SHARED_GSON ) );
    }

    @Test
    void checkVersionOrHashDetectsContentHashConflict() {
        final PageManager pm = mock( PageManager.class );
        final Page page = mock( Page.class );
        when( pm.getPage( "Existing" ) ).thenReturn( page );
        when( pm.getPureText( eq( "Existing" ), anyInt() ) ).thenReturn( "current text" );

        final String staleHash = McpToolUtils.computeContentHash( "stale text" );
        final McpSchema.CallToolResult result =
                McpToolUtils.checkVersionOrHash( pm, "Existing", 0, staleHash, McpToolUtils.SHARED_GSON );

        assertTrue( result != null && result.isError() );
        assertTrue( textOf( result ).contains( "Content hash conflict" ) );
    }

    @Test
    void checkVersionOrHashPassesWhenContentHashMatches() {
        final PageManager pm = mock( PageManager.class );
        final Page page = mock( Page.class );
        when( pm.getPage( "Existing" ) ).thenReturn( page );
        when( pm.getPureText( eq( "Existing" ), anyInt() ) ).thenReturn( "current text" );

        final String matchingHash = McpToolUtils.computeContentHash( "current text" );
        assertNull( McpToolUtils.checkVersionOrHash( pm, "Existing", 0, matchingHash, McpToolUtils.SHARED_GSON ) );
    }

    @Test
    void checkForSerializedResponseNeedsBraceExistsOrPageNameAndContent() {
        final Object[][] cases = {
            { "{\"exists\":true,\"content\":\"abcdefg\"}", true },
            { "{\"pageName\":\"Foo\",\"content\":\"abcdefg\"}", true },
            { "{\"exists\":true,\"pageName\":\"Foo\"}", false },
            { "{\"foo\":true,\"content\":\"abcdefghi\"}", false },
            { "  {\"exists\":true,\"content\":\"abcdefg\"}", true },
            { "x{\"exists\":true,\"content\":\"abcdefg\"}", false } };
        for ( final Object[] c : cases ) {
            final McpSchema.CallToolResult result = McpToolUtils.checkForSerializedResponse( ( String ) c[ 0 ] );
            assertEquals( c[ 1 ], result != null, ( String ) c[ 0 ] );
            if ( result != null ) {
                assertTrue( result.isError() );
            }
        }
    }

    @Test
    void checkForSerializedResponseLengthBoundaryIsTwentyExclusive() {
        final String tight = "{\"exists\"\"content\"";
        assertEquals( 18, tight.length() );
        assertNull( McpToolUtils.checkForSerializedResponse( tight + "  " ), "exactly 20 chars is not scanned" );
        assertTrue( McpToolUtils.checkForSerializedResponse( tight + "   " ).isError(), "21 chars is scanned" );
    }

    @Test
    void checkVersionOrHashDoesNotTouchThePageManagerWithoutExpectations() {
        final PageManager pm = mock( PageManager.class );
        final Page page = mock( Page.class );
        when( page.getVersion() ).thenReturn( 5 );
        when( pm.getPage( "Existing" ) ).thenReturn( page );
        assertNull( McpToolUtils.checkVersionOrHash( pm, "Existing", 0, null, McpToolUtils.SHARED_GSON ) );
        assertNull( McpToolUtils.checkVersionOrHash( pm, "Existing", -1, null, McpToolUtils.SHARED_GSON ) );
        org.mockito.Mockito.verifyNoInteractions( pm );
    }

    @Test
    void checkVersionOrHashChecksTheHashEvenWhenNoVersionIsExpected() {
        final PageManager pm = mock( PageManager.class );
        final Page page = mock( Page.class );
        when( pm.getPage( "Existing" ) ).thenReturn( page );
        when( pm.getPureText( eq( "Existing" ), anyInt() ) ).thenReturn( "current text" );
        assertTrue( McpToolUtils.checkVersionOrHash( pm, "Existing", -3,
                McpToolUtils.computeContentHash( "other" ), McpToolUtils.SHARED_GSON ).isError() );
    }

    @Test
    void checkVersionOrHashTreatsMissingTextAsEmptyForTheHash() {
        final PageManager pm = mock( PageManager.class );
        final Page page = mock( Page.class );
        when( pm.getPage( "Existing" ) ).thenReturn( page );
        when( pm.getPureText( eq( "Existing" ), anyInt() ) ).thenReturn( null );
        assertNull( McpToolUtils.checkVersionOrHash( pm, "Existing", 0,
                McpToolUtils.computeContentHash( "" ), McpToolUtils.SHARED_GSON ) );
    }

    @Test
    void versionConflictReportsBothVersions() {
        final PageManager pm = mock( PageManager.class );
        final Page page = mock( Page.class );
        when( page.getVersion() ).thenReturn( 5 );
        when( pm.getPage( "Existing" ) ).thenReturn( page );
        final String text = textOf( McpToolUtils.checkVersionOrHash( pm, "Existing", 4, null, McpToolUtils.SHARED_GSON ) );
        assertTrue( text.contains( "version 5" ) && text.contains( "expectedVersion was 4" ), text );
    }

    @Test
    void longAndDoubleBoundariesInStructuredNumbers() {
        final com.google.gson.JsonObject data = new com.google.gson.JsonObject();
        data.addProperty( "max", new java.math.BigDecimal( Long.MAX_VALUE ) );
        data.addProperty( "beyond", new java.math.BigDecimal( Long.MAX_VALUE ).add( java.math.BigDecimal.ONE ) );
        data.addProperty( "min", new java.math.BigDecimal( -Long.MAX_VALUE ) );
        data.addProperty( "whole", new java.math.BigDecimal( "3.0" ) );
        data.addProperty( "frac", new java.math.BigDecimal( "3.5" ) );
        final Map< ?, ? > structured = ( Map< ?, ? > ) McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, data )
                .structuredContent();
        assertEquals( Long.MAX_VALUE, structured.get( "max" ) );
        assertEquals( 9.223372036854775808E18, structured.get( "beyond" ) );
        assertEquals( -Long.MAX_VALUE, structured.get( "min" ) );
        assertEquals( 3L, structured.get( "whole" ) );
        assertEquals( 3.5, structured.get( "frac" ) );
    }

    // --- bug hunt E1 / E8 / E9 ------------------------------------------------------

    private static long timeSanitize( final String input ) {
        final long t0 = System.nanoTime();
        McpToolUtils.sanitizeErrorMessage( input );
        return ( System.nanoTime() - t0 ) / 1_000_000L;
    }

    @Test
    void sanitizeErrorMessage_isLinearOnLongIdentifiers() {
        for ( final String unit : new String[] { "a", "a." } ) {
            timeSanitize( unit.repeat( 2_000 ) ); // warm up
            final long t20 = Math.max( 1, timeSanitize( unit.repeat( 20_000 ) ) );
            final long t40 = timeSanitize( unit.repeat( 40_000 ) );
            assertTrue( t40 < 2_000, "40k took " + t40 + " ms for unit '" + unit + "'" );
            assertTrue( t40 < 3.0 * Math.max( t20, 20 ), "20k=" + t20 + " ms, 40k=" + t40 + " ms" );
        }
        assertTrue( timeSanitize( "a.".repeat( 50_000 ) ) < 2_000 );
    }

    @Test
    void sanitizeErrorMessage_stillStripsInternals() {
        assertEquals( "failed: error boom",
                McpToolUtils.sanitizeErrorMessage( "failed: java.lang.IllegalStateException boom" ) );
        assertEquals( "x [jdbc-url] y",
                McpToolUtils.sanitizeErrorMessage( "x jdbc:postgresql://h/db?user=a y" ) );
        assertEquals( "oops", McpToolUtils.sanitizeErrorMessage( "oops at com.foo.Bar.baz(Bar.java:12)" ) );
    }

    @Test
    void getIntSaturatesOutOfRangeNumbers() {
        assertEquals( Integer.MAX_VALUE, McpToolUtils.getInt( Map.of( "k", 1L << 40 ), "k", 0 ) );
        assertEquals( Integer.MAX_VALUE, McpToolUtils.getInt( Map.of( "k", 4294967297L ), "k", 0 ) );
        assertEquals( Integer.MIN_VALUE, McpToolUtils.getInt( Map.of( "k", -( 1L << 40 ) ), "k", 0 ) );
        assertEquals( Integer.MAX_VALUE, McpToolUtils.getInt( Map.of( "k", 1e30 ), "k", 0 ) );
        assertEquals( Integer.MAX_VALUE,
                McpToolUtils.getInt( Map.of( "k", new java.math.BigInteger( "99999999999999999999" ) ), "k", 0 ) );
        assertEquals( 7, McpToolUtils.getInt( Map.of( "k", Double.NaN ), "k", 7 ) );
        assertEquals( 5, McpToolUtils.getInt( Map.of( "k", 5 ), "k", 0 ) );
        assertEquals( 5, McpToolUtils.getInt( Map.of( "k", 5.9 ), "k", 0 ) );
    }

    @Test
    void paginateIsOverflowSafeAtIntegerMax() {
        final Map< String, Object > out = McpToolUtils.paginate( "x", List.of( 1, 2, 3 ),
                Map.of( "offset", 1, "limit", Integer.MAX_VALUE ), 50 );
        assertEquals( List.of( 2, 3 ), out.get( "x" ) );
        assertEquals( false, out.get( "hasMore" ) );
        final Map< String, Object > big = McpToolUtils.paginate( "x", List.of( 1, 2, 3 ),
                Map.of( "offset", Integer.MAX_VALUE, "limit", Integer.MAX_VALUE ), 50 );
        assertEquals( List.of(), big.get( "x" ) );
    }

    @Test
    void sanitizeErrorMessage_truncationDoesNotLeaveAPartialInternalName() {
        final String raw = "y".repeat( 960 ) + " at com.example.secret.Internal.method(Internal.java:12345)";
        final String out = McpToolUtils.sanitizeErrorMessage( raw );
        assertFalse( out.contains( "com.example" ), out );
        assertFalse( out.contains( "Internal" ), out );
        assertTrue( out.endsWith( "..." ), out );
        final String raw2 = "y".repeat( 985 ) + " java.lang.IllegalStateException: x";
        assertFalse( McpToolUtils.sanitizeErrorMessage( raw2 ).contains( "java.lang" ) );
    }

    @Test
    void sharedGsonWritesHtmlCharactersLiterally() {
        assertEquals( "{\"t\":\"a=b <c> & 'd'\"}",
                McpToolUtils.SHARED_GSON.toJson( Map.of( "t", "a=b <c> & 'd'" ) ) );
    }

    @Test
    void sharedGsonStillSerializesNulls() {
        final Map< String, Object > m = new java.util.LinkedHashMap<>();
        m.put( "k", null );
        assertEquals( "{\"k\":null}", McpToolUtils.SHARED_GSON.toJson( m ) );
    }

    @Test
    void jsonTextResultHasOneTextCopyAndNoStructuredContent() {
        final com.google.gson.JsonObject tree = new com.google.gson.JsonObject();
        tree.addProperty( "a", "b" );
        for ( final Object data : List.of( Map.of( "a", "b" ), tree ) ) {
            final McpSchema.CallToolResult result = McpToolUtils.jsonTextResult( McpToolUtils.SHARED_GSON, data );
            assertNull( result.structuredContent() );
            assertEquals( 1, result.content().size() );
            assertEquals( McpToolUtils.SHARED_GSON.toJson( data ),
                    ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text() );
            assertFalse( result.isError() );
        }
    }
}
