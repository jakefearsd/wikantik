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
package com.wikantik.its;

import com.codeborne.selenide.Condition;
import com.codeborne.selenide.Selenide;
import com.codeborne.selenide.WebDriverRunner;
import com.wikantik.pages.spa.ViewWikiPage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.Dimension;

import java.time.Duration;

import static com.codeborne.selenide.Selenide.$;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A wide table stays inside the article column. The decision log's index held one inline code of 130 characters
 * without a break, which made the table 1700 px wide, and it was drawn underneath "On this page".
 */
public class WideTableIT extends WithIntegrationTestSetup {

    private static final Duration WAIT = Duration.ofSeconds( 30 );
    private static final long TS = System.currentTimeMillis();
    private static final String LONG_TOKEN = "WideTableToken" + TS;
    private static final String MANY_COLUMNS = "WideTableColumns" + TS;
    private static final String HEADINGS = "\n\n## First\n\ntext\n\n## Second\n\ntext\n\n## Third\n\ntext\n";

    private Dimension original;

    @BeforeAll
    static void seed() throws Exception {
        RestSeedHelper.writePage( LONG_TOKEN, "# " + LONG_TOKEN + "\n\n| ID | Decision | Binds |\n|---|---|---|\n"
            + "| SA-43 | The gauges are `pressroom_backup_copy_" + "last_run_timestamp_seconds_".repeat( 5 )
            + "` and nothing else | Pressroom |\n" + HEADINGS );
        final String cells = "| extraordinary ".repeat( 14 ) + "|\n";
        RestSeedHelper.writePage( MANY_COLUMNS, "# " + MANY_COLUMNS + "\n\n" + cells + "|---".repeat( 14 ) + "|\n"
            + cells + HEADINGS );
    }

    @AfterAll
    static void cleanUp() {
        RestSeedHelper.deletePageQuietly( LONG_TOKEN );
        RestSeedHelper.deletePageQuietly( MANY_COLUMNS );
    }

    @BeforeEach
    void desktopWindow() {
        Selenide.open( "about:blank" );
        original = WebDriverRunner.getWebDriver().manage().window().getSize();
        WebDriverRunner.getWebDriver().manage().window().setSize( new Dimension( 1500, 900 ) );
    }

    @AfterEach
    void restoreWindow() {
        WebDriverRunner.getWebDriver().manage().window().setSize( original );
    }

    /** Opens the page and answers the first table's distance to the table of contents, in px; negative is an overlap. */
    private static long gapToTableOfContents( final String page, final String box ) {
        ViewWikiPage.open( page );
        $( ".page-toc" ).shouldBe( Condition.visible, WAIT );
        $( ".article-prose table" ).shouldBe( Condition.visible, WAIT );
        return px( "document.querySelector('.page-toc').getBoundingClientRect().left"
            + " - document.querySelector('" + box + "').getBoundingClientRect().right" );
    }

    private static long px( final String expression ) {
        final Number n = Selenide.executeJavaScript( "return Math.round(" + expression + ");" );
        return n.longValue();
    }

    @Test
    void aLongCodeInACellBreaksInsteadOfWideningTheTable() {
        final long gap = gapToTableOfContents( LONG_TOKEN, ".article-prose table" );
        assertTrue( gap >= 0, "the table runs " + -gap + " px into the table of contents" );
        assertEquals( 1L, px( "(() => { const r = document.createRange();"
            + " r.selectNodeContents(document.querySelector('.article-prose tbody td').firstChild);"
            + " return new Set([...r.getClientRects()].map(c => Math.round(c.top))).size <= 2 ? 1 : 0; })()" ),
            "the short ID beside it is not chopped into letters" );
    }

    @Test
    void aTableTooWideForTheColumnScrollsInsideIt() {
        final long gap = gapToTableOfContents( MANY_COLUMNS, ".article-prose .table-scroll" );
        assertTrue( gap >= 0, "the table's box runs " + -gap + " px into the table of contents" );
        assertTrue( px( "(b => b.scrollWidth - b.clientWidth)(document.querySelector('.table-scroll'))" ) > 0,
            "the rest of the table is reached by scrolling" );
        assertEquals( 0L, px( "Math.max(0, document.documentElement.scrollWidth - document.documentElement.clientWidth)" ),
            "the page itself does not scroll sideways" );
        assertEquals( 0L, px( "document.querySelector('.article-prose table').getBoundingClientRect().left"
            + " - document.querySelector('.article-prose').getBoundingClientRect().left" ),
            "the table starts where the text starts" );
    }
}
