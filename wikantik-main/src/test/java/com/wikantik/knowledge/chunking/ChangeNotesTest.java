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
package com.wikantik.knowledge.chunking;

import com.wikantik.knowledge.chunking.ChangeNotes.Note;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Which sections a "Changed by" or "Superseded by" note covers, and what does not count as one. */
class ChangeNotesTest {

    private static final Note CHANGED = new Note( false, "Changed by SA-87 (2026-12-26): the stand-by moved." );
    private static final String NOTE = "> **Changed by SA-87** (2026-12-26): the stand-by moved.\n";

    @ParameterizedTest
    @ValueSource( strings = { "\n", "\r\n" } )
    void aNoteCoversItsSectionAndItsSubSectionsOnly( final String eol ) {
        final String body = ( "# Log\n\n## SA-86: Embeds\n\n" + NOTE + "\nBody.\n\n### Way back\n\nMore.\n\n## SA-85: Other\n\nText.\n" )
                .replace( "\n", eol );

        assertEquals( Map.of( List.of( "Log", "SA-86: Embeds" ), List.of( CHANGED ),
                List.of( "Log", "SA-86: Embeds", "Way back" ), List.of( CHANGED ) ), ChangeNotes.byHeadingPath( body ) );
    }

    @Test
    void aNoteUnderThePageTitleCoversThePageAndComesFirst() {
        final Map< List< String >, List< Note > > notes = ChangeNotes.byHeadingPath(
                "# Page\n> **Superseded by NewPage**\n\nIntro.\n\n## Part\n" + NOTE + "\nBody.\n" );

        final Note page = new Note( true, "Superseded by NewPage" );
        assertEquals( List.of( page ), notes.get( List.of( "Page" ) ) );
        assertEquals( List.of( page, CHANGED ), notes.get( List.of( "Page", "Part" ) ) );
    }

    @ParameterizedTest
    @ValueSource( strings = { "\n", "\n>\n", "\n\n" } )
    void twoNotesOnOneSectionKeepTheirOrder( final String between ) {
        final String body = "## A\n\n> **Changed by SA-28**: the name.\n> Wrapped line." + between
                + "> **Changed by [SA-30](Log)** (2026-12-01): read-only.\n\nBody.\n";

        assertEquals( List.of( new Note( false, "Changed by SA-28: the name. Wrapped line." ),
                new Note( false, "Changed by [SA-30](Log) (2026-12-01): read-only." ) ),
                ChangeNotes.byHeadingPath( body ).get( List.of( "A" ) ) );
    }

    @ParameterizedTest
    @ValueSource( strings = {
        "## A\n\nBody first.\n\n> **Changed by SA-87**: later in the section.\n",
        "## A\n\n```markdown\n> **Changed by SA-87**: an example.\n```\n",
        "## A\n\n> ```markdown\n> **Superseded by SA-9**: an example.\n> ```\n\nBody.\n",
        "## A\n\n> **Changed by** nobody.\n",
        "## A\n\n> Changed by SA-87, but not bold.\n",
        "## A\n\n> See the note **Changed by SA-87** elsewhere.\n",
        "## A\n\n**Changed by SA-87**: not a quote.\n",
        "> **Changed by SA-87**: above any heading.\n\nBody.\n" } )
    void whatIsNotANoteDirectlyUnderAHeadingIsOrdinaryText( final String body ) {
        assertEquals( Map.of(), ChangeNotes.byHeadingPath( body ) );
    }

    /** The lookup is by the path a chunk carries, so the two must agree on skipped levels and heading markup. */
    @Test
    void pathsAreTheOnesTheChunkerRecords() {
        final String body = "### Deep *first*\n" + NOTE + "\nBody text long enough to be a chunk of its own.\n";
        final List< String > chunkPath = new ContentChunker( new ContentChunker.Config( 100, 300, 5, 2 ) )
                .chunk( "P", new com.wikantik.api.frontmatter.ParsedPage( Map.of(), body ) ).get( 0 ).headingPath();

        assertEquals( Map.of( chunkPath, List.of( CHANGED ) ), ChangeNotes.byHeadingPath( body ) );
    }

    @Test
    void aNoteTheServedTextAlreadyShowsIsNotRepeated() {
        final Note other = new Note( false, "Changed by SA-88: also this." );
        final List< Note > both = List.of( CHANGED, other );
        assertEquals( List.of( other ), ChangeNotes.notIn( "## SA-86\r\n\r\n> **Changed by SA-87**\r\n> (2026-12-26): the stand-by moved.\r\n\r\nBody.", both ) );
        assertEquals( both, ChangeNotes.notIn( "A later part of the entry.", both ) );
    }

    @Test
    void theNotesOfTwoSectionsWithTheSamePathAreJoined() {
        assertEquals( List.of( CHANGED ), ChangeNotes.byHeadingPath( "## A\n\nOne.\n\n## A\n" + NOTE + "\nTwo.\n" ).get( List.of( "A" ) ) );
        assertEquals( Map.of(), ChangeNotes.byHeadingPath( null ) );
    }

    /** A superseded section loses its text in a briefing, so a valid namesake must not be taken for one. */
    @Test
    void aPathIsSupersededOnlyWhenEverySectionWithItIs() {
        final String replaced = "## Rollback\n\n> **Superseded by X**\n\nOld.\n\n";
        assertEquals( Map.of( List.of( "Rollback" ), List.of( new Note( false, "Superseded by X" ) ) ),
                ChangeNotes.byHeadingPath( "## Rollback\n\nStill right.\n\n" + replaced ) );
        assertEquals( Map.of( List.of( "Rollback" ), List.of( new Note( true, "Superseded by X" ) ) ),
                ChangeNotes.byHeadingPath( replaced + replaced ) );
    }
}
