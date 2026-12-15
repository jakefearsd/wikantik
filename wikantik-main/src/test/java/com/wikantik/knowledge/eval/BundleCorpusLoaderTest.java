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
package com.wikantik.knowledge.eval;

import com.wikantik.api.eval.BundleCategory;
import com.wikantik.api.eval.BundleEvalQuestion;
import org.junit.jupiter.api.Test;
import java.io.StringReader;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class BundleCorpusLoaderTest {

    @Test
    void groups_rows_by_query_id_and_parses_heading_path() {
        final String csv = String.join( "\n",
            "# comment line",
            "query_id,query,category,gold_canonical_id,gold_heading_path,notes",
            "q1,how do I deploy,SIMILARITY,01DEP,Deploy>Local,seed",
            "q1,how do I deploy,SIMILARITY,01DEP,Deploy>Docker,seed",
            "q2,what uses the SHACL gate,RELATIONAL,01ONT,Validation,relational" );

        final List<BundleEvalQuestion> qs = BundleCorpusLoader.parse( new StringReader( csv ) );

        assertEquals( 2, qs.size() );
        final BundleEvalQuestion q1 = qs.stream().filter( q -> q.queryId().equals("q1") ).findFirst().orElseThrow();
        assertEquals( BundleCategory.SIMILARITY, q1.category() );
        assertEquals( 2, q1.goldSections().size() );
        assertEquals( List.of( "Deploy", "Local" ), q1.goldSections().get( 0 ).headingPath() );
        final BundleEvalQuestion q2 = qs.stream().filter( q -> q.queryId().equals("q2") ).findFirst().orElseThrow();
        assertEquals( BundleCategory.RELATIONAL, q2.category() );
    }

    @Test
    void rejects_unknown_category() {
        final String csv = String.join( "\n",
            "query_id,query,category,gold_canonical_id,gold_heading_path,notes",
            "q1,x,NONSENSE,01A,Setup,n" );
        assertThrows( IllegalArgumentException.class,
            () -> BundleCorpusLoader.parse( new StringReader( csv ) ) );
    }

    private static List< BundleEvalQuestion > load( final String rows ) {
        return BundleCorpusLoader.parse( new StringReader( rows ) );
    }

    @Test
    void quotedFieldKeepsItsComma() {
        final var qs = load( "q1,\"a, b\",SIMILARITY,01ID,\"Scrum: Control, Cadence>Sprint Goal\",n" );
        assertEquals( "a, b", qs.get( 0 ).query() );
        assertEquals( List.of( "Scrum: Control, Cadence", "Sprint Goal" ),
            qs.get( 0 ).goldSections().get( 0 ).headingPath() );
    }

    @Test
    void doubledQuoteIsOneQuote() {
        final var qs = load( "q1,\"say \"\"hi\"\"\",SIMILARITY,01ID,Setup,n" );
        assertEquals( "say \"hi\"", qs.get( 0 ).query() );
    }

    @Test
    void unbalancedQuoteFailsNamingTheLine() {
        final var ex = assertThrows( IllegalArgumentException.class,
            () -> load( "query_id,query,category,gold_canonical_id,gold_heading_path,notes\nq1,\"oops,SIMILARITY,01ID,Setup,n" ) );
        assertTrue( ex.getMessage().contains( "line 2" ), ex.getMessage() );
    }

    @Test
    void absentRowHasNoGold() {
        final var qs = load( "a01,fractional indexing,ABSENT,,,probe" );
        assertEquals( BundleCategory.ABSENT, qs.get( 0 ).category() );
        assertTrue( qs.get( 0 ).goldSections().isEmpty() );
    }

    @Test
    void goldlessRowOutsideAbsentIsRefused() {
        assertThrows( IllegalArgumentException.class, () -> load( "q1,x,SIMILARITY,,,n" ) );
    }

    @Test
    void baselineAndGoldFlags() {
        assertTrue( BundleCategory.SIMILARITY.isBaseline() );
        assertTrue( BundleCategory.RELATIONAL.isBaseline() );
        assertTrue( BundleCategory.BOUNDARY.isBaseline() );
        assertFalse( BundleCategory.EXTERNAL.isBaseline() );
        assertFalse( BundleCategory.ABSENT.isBaseline() );
        assertFalse( BundleCategory.PARAPHRASE.isBaseline() );
        assertFalse( BundleCategory.ABSENT.hasGold() );
        assertTrue( BundleCategory.EXTERNAL.hasGold() );
        assertTrue( BundleCategory.PARAPHRASE.hasGold() );
        assertTrue( BundleCategory.SIMILARITY.hasGold() );
    }

    @Test
    void shippedExternalAndAbsentCorporaLoad() {
        final var external = BundleCorpusLoader.load( Path.of( "..", "eval", "bundle-corpus", "queries-external.csv" ) );
        assertEquals( 16, external.size() );
        assertTrue( external.stream().allMatch( q -> q.category() == BundleCategory.EXTERNAL ) );
        assertEquals( 32, external.stream().mapToInt( q -> q.goldSections().size() ).sum() );
        final var absent = BundleCorpusLoader.load( Path.of( "..", "eval", "bundle-corpus", "queries-absent.csv" ) );
        assertEquals( 10, absent.size() );
        assertTrue( absent.stream().allMatch( q -> q.category() == BundleCategory.ABSENT && q.goldSections().isEmpty() ) );
    }

    @Test
    void identifierRowsLoad() {
        final var qs = load( "e01,which property sets the CORS origins,IDENTIFIER,01ID,Configuration Reference > Key properties,n" );
        assertEquals( BundleCategory.IDENTIFIER, qs.get( 0 ).category() );
        assertEquals( List.of( "Configuration Reference", "Key properties" ),
            qs.get( 0 ).goldSections().get( 0 ).headingPath() );
    }

    @Test
    void shippedIdentifierCorpusLoads() {
        final var ids = BundleCorpusLoader.load( Path.of( "..", "eval", "bundle-corpus", "queries-identifiers.csv" ) );
        assertEquals( IDENTIFIER_QUESTIONS, ids.size() );
        assertTrue( ids.stream().allMatch( q -> q.category() == BundleCategory.IDENTIFIER ) );
        assertEquals( IDENTIFIER_GOLDS, ids.stream().mapToInt( q -> q.goldSections().size() ).sum() );
    }

    private static final int IDENTIFIER_QUESTIONS = 34;
    private static final int IDENTIFIER_GOLDS = 34;
}
