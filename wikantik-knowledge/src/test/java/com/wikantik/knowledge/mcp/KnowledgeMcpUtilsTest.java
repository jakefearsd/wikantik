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

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for the Gson + argument-parsing helpers in
 * {@link KnowledgeMcpUtils}. These paths are exercised indirectly by the
 * tool tests, but direct coverage here pins the invariants (null safety,
 * ISO-8601 round-trip).
 */
class KnowledgeMcpUtilsTest {

    @Test
    void instantAdapter_roundTripsIsoString() {
        final Instant value = Instant.parse( "2026-04-24T12:00:00Z" );
        final String json = KnowledgeMcpUtils.GSON.toJson( value );
        assertEquals( "\"2026-04-24T12:00:00Z\"", json );
        final Instant back = KnowledgeMcpUtils.GSON.fromJson( json, Instant.class );
        assertEquals( value, back );
    }

    @Test
    void instantAdapter_writesNullAsJsonNull() {
        final String json = KnowledgeMcpUtils.GSON.toJson( null, Instant.class );
        assertEquals( "null", json );
    }

    @Test
    void instantAdapter_readsNullFromJsonNull() {
        assertNull( KnowledgeMcpUtils.GSON.fromJson( "null", Instant.class ) );
    }

    @Test
    void asString_nullReturnsNull() {
        assertNull( KnowledgeMcpUtils.asString( null ) );
    }

    @Test
    void asString_nonNullReturnsToString() {
        assertEquals( "42", KnowledgeMcpUtils.asString( 42 ) );
        assertEquals( "hello", KnowledgeMcpUtils.asString( "hello" ) );
    }

    @Test
    void asStringList_nullReturnsNull() {
        assertNull( KnowledgeMcpUtils.asStringList( null ) );
    }

    @Test
    void asStringList_nonListReturnsNull() {
        assertNull( KnowledgeMcpUtils.asStringList( "not-a-list" ) );
    }

    @Test
    void asStringList_coercesAndStripsNulls() {
        final List< String > out = KnowledgeMcpUtils.asStringList( Arrays.asList( "a", null, 7 ) );
        assertEquals( List.of( "a", "7" ), out );
    }

    @Test
    void asInstant_nullReturnsNull() {
        assertNull( KnowledgeMcpUtils.asInstant( null ) );
    }

    @Test
    void asInstant_nonStringReturnsNull() {
        assertNull( KnowledgeMcpUtils.asInstant( 42 ) );
    }

    @Test
    void asInstant_blankReturnsNull() {
        assertNull( KnowledgeMcpUtils.asInstant( "   " ) );
    }

    @Test
    void asInstant_parsesIsoValue() {
        assertEquals( Instant.parse( "2026-04-24T00:00:00Z" ),
            KnowledgeMcpUtils.asInstant( "2026-04-24T00:00:00Z" ) );
    }

    @Test
    void asInstant_rejectsInvalidString() {
        assertThrows( IllegalArgumentException.class,
            () -> KnowledgeMcpUtils.asInstant( "not-a-date" ) );
    }

    @Test
    void optionalAdapter_writesEmptyOptionalAsJsonNull() {
        assertEquals( "null", KnowledgeMcpUtils.GSON.toJson( Optional.empty(), Optional.class ) );
    }

    @Test
    void optionalAdapter_writesBooleanContentsUnwrapped() {
        assertEquals( "true", KnowledgeMcpUtils.GSON.toJson( Optional.of( true ), Optional.class ) );
    }

    @Test
    void optionalAdapter_writesNumberContentsUnwrapped() {
        assertEquals( "42", KnowledgeMcpUtils.GSON.toJson( Optional.of( 42 ), Optional.class ) );
    }

    @Test
    void optionalAdapter_writesOtherContentsAsString() {
        assertEquals( "\"hello\"", KnowledgeMcpUtils.GSON.toJson( Optional.of( "hello" ), Optional.class ) );
    }

    @Test
    void optionalAdapter_readsJsonNullAsEmptyOptional() {
        assertEquals( Optional.empty(), KnowledgeMcpUtils.GSON.fromJson( "null", Optional.class ) );
    }

    @Test
    void optionalAdapter_readsNonNullTokenAsEmptyOptional() {
        // Deserialization is not a supported round-trip for MCP responses; any non-null
        // token is skipped and Optional.empty() is returned rather than throwing.
        assertEquals( Optional.empty(), KnowledgeMcpUtils.GSON.fromJson( "\"some-value\"", Optional.class ) );
    }

    private static final class OptHolder {
        Optional< String > o;
        int after;
    }

    private static final class Holder {
        Instant at;
        int after;
    }

    @Test
    void instantAdapter_readsJsonNullAndLeavesTheNextFieldReadable() {
        // nextNull() must consume the null token, otherwise the following field is misparsed.
        final Holder h = KnowledgeMcpUtils.GSON.fromJson( "{\"at\":null,\"after\":7}", Holder.class );
        assertNull( h.at );
        assertEquals( 7, h.after );
    }

    @Test
    void instantAdapter_readsIsoStringAndWritesItBack() {
        final Holder h = KnowledgeMcpUtils.GSON.fromJson( "{\"at\":\"2026-04-24T00:00:00Z\",\"after\":1}", Holder.class );
        assertEquals( Instant.parse( "2026-04-24T00:00:00Z" ), h.at );
        assertEquals( "\"2026-04-24T00:00:00Z\"", KnowledgeMcpUtils.GSON.toJson( h.at, Instant.class ) );
    }

    @Test
    void optionalAdapter_readsNullFieldAndLeavesTheNextFieldReadable() {
        final OptHolder h = KnowledgeMcpUtils.GSON.fromJson( "{\"o\":null,\"after\":9}", OptHolder.class );
        assertEquals( Optional.empty(), h.o );
        assertEquals( 9, h.after );
    }

    @Test
    void gsonWritesHtmlCharactersLiterally() {
        assertEquals( "{\"t\":\"a=b <c> & 'd'\"}",
                KnowledgeMcpUtils.GSON.toJson( java.util.Map.of( "t", "a=b <c> & 'd'" ) ) );
    }
}
