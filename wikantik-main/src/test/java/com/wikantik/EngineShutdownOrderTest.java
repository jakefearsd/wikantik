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
package com.wikantik;

import com.wikantik.audit.AuditWiringHelper;
import com.wikantik.audit.AuditWriterThread;
import com.wikantik.cache.CachingManager;
import com.wikantik.collab.adapter.CollabWiring;
import com.wikantik.event.WikiEngineEvent;
import com.wikantik.event.WikiEventListener;
import com.wikantik.featured.FeaturedEngagementScheduler;
import com.wikantik.filters.FilterManager;
import com.wikantik.insights.runtime.InsightsBackground;
import com.wikantik.ontology.runtime.OntologyRuntime;
import com.wikantik.search.embedding.AsyncEmbeddingIndexListener;
import com.wikantik.search.embedding.BootstrapEmbeddingIndexer;
import com.wikantik.search.hybrid.LuceneHnswChunkVectorIndex;
import com.wikantik.search.hybrid.QueryEmbedder;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.mockito.stubbing.Answer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Pins the order in which stopping the engine closes its services, each exactly once. */
class EngineShutdownOrderTest {

    static final List< String > ORDER = List.of( "event", "OntologyRuntime", "CachingManager", "FilterManager",
        "CollabWiring", "AsyncEmbeddingIndexListener", "QueryEmbedder", "BootstrapEmbeddingIndexer",
        "LuceneHnswChunkVectorIndex", "InsightsBackground", "FeaturedEngagementScheduler", "AuditWriterThread" );

    /** Puts a stand-in for every service that a stop closes into {@code engine}; each writes its name down when closed. */
    static List< String > standIns( final WikiEngine engine ) throws Exception {
        final List< String > closed = Collections.synchronizedList( new ArrayList<>() );
        final WikiEventListener onStop = event -> {
            if ( event instanceof WikiEngineEvent e && e.getType() == WikiEngineEvent.SHUTDOWN ) {
                closed.add( "event" );
            }
        };
        engine.addWikiEventListener( onStop );
        engine.setAttribute( "keeps the listener, which is held weakly", onStop );
        closeable( engine, OntologyRuntime.class, closed );
        closeable( engine, CollabWiring.class, closed );
        closeable( engine, AsyncEmbeddingIndexListener.class, closed );
        closeable( engine, QueryEmbedder.class, closed );
        closeable( engine, BootstrapEmbeddingIndexer.class, closed );
        closeable( engine, InsightsBackground.class, closed );
        closeable( engine, FeaturedEngagementScheduler.class, closed );

        final CachingManager caches = Mockito.spy( engine.getManager( CachingManager.class ) );
        Mockito.doAnswer( call -> {
            closed.add( "CachingManager" );
            return call.callRealMethod();
        } ).when( caches ).shutdown();
        engine.setManager( CachingManager.class, caches );
        final FilterManager filters = Mockito.spy( engine.getManager( FilterManager.class ) );
        Mockito.doAnswer( call -> {
            closed.add( "FilterManager" );
            return call.callRealMethod();
        } ).when( filters ).destroy();
        engine.setManager( FilterManager.class, filters );

        final LuceneHnswChunkVectorIndex index = Mockito.mock( LuceneHnswChunkVectorIndex.class );
        Mockito.doAnswer( noted( closed, "LuceneHnswChunkVectorIndex" ) ).when( index ).close();
        engine.setChunkVectorIndex( index );

        final AuditWriterThread writer = Mockito.mock( AuditWriterThread.class );
        Mockito.doAnswer( noted( closed, "AuditWriterThread" ) ).when( writer ).shutdownAndDrain( Mockito.any() );
        engine.setManager( AuditWiringHelper.Wired.class, new AuditWiringHelper.Wired( null, writer, null, null, null ) );
        return closed;
    }

    private static Answer< Void > noted( final List< String > closed, final String name ) {
        return call -> {
            closed.add( name );
            return null;
        };
    }

    private static < T extends AutoCloseable > void closeable( final WikiEngine engine, final Class< T > type,
            final List< String > closed ) throws Exception {
        final T service = Mockito.mock( type );
        Mockito.doAnswer( noted( closed, type.getSimpleName() ) ).when( service ).close();
        engine.setManager( type, service );
    }

    @Test
    void stoppingClosesEveryServiceOnceInOrder() throws Exception {
        final TestEngine engine = TestEngine.build();
        final List< String > closed = standIns( engine );
        engine.stop();
        assertEquals( ORDER, closed );
    }
}
