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
package com.wikantik.search.embedding;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ChunkEmbedderTest {

    private final TextEmbeddingClient client = mock( TextEmbeddingClient.class );
    private final ChunkEmbedder embedder = new ChunkEmbedder( client );
    private final List< Long > sleeps = new ArrayList<>();

    ChunkEmbedderTest() {
        embedder.configureTransientRetry( 2, sleeps::add );
    }

    private static final List< UUID > IDS = List.of( UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID() );

    @Test
    void transientFailureDuringPerItemFallbackIsRethrownNotPoisoned() {
        final EmbeddingException transientFailure = new EmbeddingException( "backend down", true );
        when( client.embed( any(), any() ) ).thenAnswer( inv -> {
            final List< String > texts = inv.getArgument( 0 );
            if ( texts.size() > 1 ) {
                throw new EmbeddingException( "batch poisoned" );        // non-transient: go per-item
            }
            if ( texts.get( 0 ).equals( "b" ) ) {
                throw transientFailure;                                   // backend dies mid-fallback
            }
            return List.of( new float[] { 1f } );
        } );

        final EmbeddingException thrown = assertThrows( EmbeddingException.class,
            () -> embedder.embedBatchSkippingPoisoned( IDS, List.of( "a", "b", "c" ) ) );
        assertSame( transientFailure, thrown );
        assertTrue( thrown.isTransient() );
        assertTrue( sleeps.isEmpty(), "a non-transient batch failure must not back off" );
    }

    @Test
    void nonTransientPerItemFailureIsPoisonedAsNullInItsSlot() {
        final float[] va = { 1f };
        final float[] vc = { 3f };
        when( client.embed( any(), any() ) ).thenAnswer( inv -> {
            final List< String > texts = inv.getArgument( 0 );
            if ( texts.size() > 1 ) {
                throw new EmbeddingException( "batch poisoned" );
            }
            return switch ( texts.get( 0 ) ) {
                case "a" -> List.of( va );
                case "b" -> throw new EmbeddingException( "bad chunk" );
                default -> List.of( vc );
            };
        } );

        final List< float[] > out = embedder.embedBatchSkippingPoisoned( IDS, List.of( "a", "b", "c" ) );
        assertEquals( 3, out.size() );
        assertArrayEquals( va, out.get( 0 ) );
        assertNull( out.get( 1 ) );
        assertArrayEquals( vc, out.get( 2 ) );
    }

    @Test
    void transientBatchFailureRetriesWithBackoffThenAborts() {
        when( client.embed( any(), any() ) ).thenThrow( new EmbeddingException( "503", true ) );

        final EmbeddingException thrown = assertThrows( EmbeddingException.class,
            () -> embedder.embedBatchSkippingPoisoned( IDS.subList( 0, 1 ), List.of( "a" ) ) );
        assertTrue( thrown.isTransient() );
        assertEquals( List.of( 500L, 1000L ), sleeps );
    }
}
