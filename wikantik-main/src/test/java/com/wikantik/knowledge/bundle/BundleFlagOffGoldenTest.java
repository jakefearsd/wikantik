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
package com.wikantik.knowledge.bundle;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.wikantik.api.bundle.BundleAssemblyService;
import com.wikantik.api.bundle.BundleOptions;
import com.wikantik.api.bundle.RetrievalMode;
import com.wikantik.api.core.Page;
import com.wikantik.api.knowledge.ContextRetrievalService;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.knowledge.chunking.ContentChunkRepository.MentionableChunk;
import com.wikantik.pagegraph.spine.PageCanonicalIdsDao;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Pins the context bundle served by the shipped {@code ini/wikantik.properties} defaults: every ranking option
 * the file declares is off, so the bundles for a fixed candidate source must match the checked-in golden
 * byte for byte. A change that alters the output with its flag at the default fails here.
 */
class BundleFlagOffGoldenTest {

    private static final Path SHIPPED_INI = Path.of( "src/main/resources/ini/wikantik.properties" );
    private static final Path GOLDEN = Path.of( "src/test/resources/bundle/flag-off-golden.json" );

    private static CandidateSection sec( final String slug, final double score, final String text, final String... path ) {
        return new CandidateSection( slug, List.of( path ), text, score );
    }

    /** 18 candidates over 5 pages, in relevance order, with navigational and ordinary sections mixed. */
    private static List< CandidateSection > fixture() {
        return List.of(
            sec( "KanbanBasics", 0.91, "WIP limits cap the work in progress per column.\nA limit of three keeps flow steady.", "Kanban", "WIP limits" ),
            sec( "KanbanBasics", 0.90, "Pull work only when a slot is free.\n\nBlocked cards stay in their column.", "Kanban", "Pull system" ),
            sec( "KanbanBasics", 0.88, "- [Scrum](Scrum)\n- [Flow metrics](FlowMetrics)\n- [[Cadences]]", "Kanban", "Overview" ),
            sec( "ScrumGuide", 0.87, "Sprints are time boxes of one month or less.\nEach sprint has a goal.", "Scrum", "Sprints" ),
            sec( "KanbanBasics", 0.85, "Limits are tuned from cycle time data.\nStart with team size.", "Kanban", "Tuning limits" ),
            sec( "KanbanBasics", 0.84, "[Kanban Guide](https://example.com/guide)\n[Little's Law](https://example.com/little)", "Kanban", "References" ),
            sec( "FlowMetrics", 0.83, "Cycle time is elapsed time from start to finish.\n\nThroughput counts finished items per week.", "Metrics", "Cycle time" ),
            sec( "ScrumGuide", 0.82, "Scrum, Kanban, XP.", "Scrum", "7. See Also" ),
            sec( "FlowMetrics", 0.80, "Little's Law ties WIP, throughput and cycle time together.", "Metrics", "Little's Law" ),
            sec( "ScrumGuide", 0.79, "The product owner orders the backlog.\nThe developers pick the sprint backlog.", "Scrum", "Roles" ),
            sec( "TeamAgreements", 0.77, "Agree on WIP limits as a team.\nRevisit them at each retrospective.", "Agreements", "Working agreements" ),
            sec( "KanbanBasics", 0.75, "[A](A) [B](B) [C](C) [D](D)", "Kanban", "Related Pages" ),
            sec( "FlowMetrics", 0.73, "Plot cumulative flow to spot bottlenecks.\nA widening band means queues are growing.", "Metrics", "Cumulative flow" ),
            sec( "TeamAgreements", 0.71, "- [Kanban](KanbanBasics)\n- [Scrum](ScrumGuide)\n- [Metrics](FlowMetrics)\n- [[Retros]]", "Agreements", "Where to Go Next" ),
            sec( "RetroFormats", 0.69, "Start, stop, continue.\nFour Ls.\nSailboat.", "Retrospectives", "Formats" ),
            sec( "RetroFormats", 0.66, "Keep the timebox short.\n\nRotate the facilitator.", "Retrospectives", "Facilitation" ),
            sec( "ScrumGuide", 0.62, "Daily scrum lasts fifteen minutes.", "Scrum", "Events", "Daily scrum" ),
            sec( "RetroFormats", 0.58, "Relational databases store rows.\nUnrelated to retros.", "Retrospectives", "Relational Model" ) );
    }

    /**
     * The fixture candidates, each pooling chunk 0, over a chunk store holding a longer stored section than the
     * candidate's text: with whole-section expansion off, that continuation must not be served.
     */
    private static final class StoredChunksSource implements SectionCandidateSource {
        @Override
        public SectionCandidates candidates( final String query ) {
            final List< CandidateSection > sections = fixture();
            final Map< SectionKey, List< Integer > > pooled = new HashMap<>();
            for ( final CandidateSection cs : sections ) {
                pooled.put( new SectionKey( cs.slug(), cs.headingPath() ), List.of( 0 ) );
            }
            return SectionCandidates.of( sections, 0.91, true, pooled );
        }

        @Override
        public List< MentionableChunk > sectionChunks( final String slug, final List< String > headingPath ) {
            final String own = fixture().stream()
                .filter( cs -> cs.slug().equals( slug ) && cs.headingPath().equals( headingPath ) )
                .map( CandidateSection::text ).findFirst().orElse( "" );
            return List.of(
                new MentionableChunk( UUID.randomUUID(), slug, 0, headingPath, own ),
                new MentionableChunk( UUID.randomUUID(), slug, 1, headingPath, "A stored continuation of this section." ) );
        }
    }

    private static BundleAssemblyService shippedService() throws IOException {
        final Properties shipped = new Properties();
        try ( InputStream in = Files.newInputStream( SHIPPED_INI ) ) {
            shipped.load( in );
        }
        shipped.setProperty( "wikantik.bundle.expand.enabled", "false" );
        final PageCanonicalIdsDao dao = mock( PageCanonicalIdsDao.class );
        when( dao.findBySlug( anyString() ) ).thenAnswer( inv -> {
            final String slug = inv.getArgument( 0 );
            return Optional.of( new PageCanonicalIdsDao.Row( "01-" + slug, slug, "title", "article", "cluster", null, null ) );
        } );
        final PageManager pm = mock( PageManager.class );
        final Page page = mock( Page.class );
        when( page.getVersion() ).thenReturn( 3 );
        when( pm.getPageWithoutMetadata( anyString(), anyInt() ) ).thenReturn( page );
        when( pm.getPureText( anyString(), anyInt() ) ).thenReturn( null );
        final ContextRetrievalService retrieval = mock( ContextRetrievalService.class );
        final SectionCandidateSource source = new StoredChunksSource();
        return BundleServiceWiring.build( retrieval, Map.of( RetrievalMode.HYBRID, source ), dao, pm, shipped );
    }

    @Test
    void shippedDefaultsWithoutExpansionAreByteIdentical() throws IOException {
        final BundleAssemblyService svc = shippedService();
        final List< Object > bundles = new ArrayList<>();
        bundles.add( svc.assemble( "kanban wip limits" ) );
        bundles.add( svc.assemble( "sources for kanban" ) );
        bundles.add( svc.assemble( "kanban wip limits", new BundleOptions( RetrievalMode.HYBRID, 6 ) ) );
        final Gson gson = new GsonBuilder().serializeNulls().setPrettyPrinting().create();
        final String actual = gson.toJson( bundles ) + "\n";
        if ( !Files.exists( GOLDEN ) ) {
            Files.createDirectories( GOLDEN.getParent() );
            Files.writeString( GOLDEN, actual, StandardCharsets.UTF_8 );
            fail( "golden written; re-run" );
        }
        assertEquals( Files.readString( GOLDEN, StandardCharsets.UTF_8 ), actual,
            "the shipped defaults, expansion off, must serve the checked-in golden bundles" );
    }
}
