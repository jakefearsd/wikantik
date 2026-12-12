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

import com.wikantik.api.frontmatter.ParsedPage;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class ContentChunkerTest {

    private final ContentChunker chunker = new ContentChunker(
        new ContentChunker.Config(512, 8, 0, 0));   // floor 0: every section stands alone

    // Production-like config (floor 24 < mergeForward 150) for the fragment-floor cases.
    private final ContentChunker flooredChunker = new ContentChunker(
        new ContentChunker.Config(512, 150, 24, 0));

    /** A body is never read for frontmatter: a leading "---" pair is two thematic breaks, and both markers go. */
    @Test
    void chunkableBodyStripsMarkersOfABodyOpeningWithAThematicBreak() {
        final String body = ContentChunker.chunkableBody( "---\nPara ^h\n\n---\n\nMore ^m2\n" );
        assertFalse( body.contains( "^h" ) || body.contains( "^m2" ), body );
    }

    /** The chunker shares one flexmark parser across threads; concurrent chunking must match sequential chunking. */
    @Test
    void concurrentChunkingMatchesSequentialChunking() throws Exception {
        final List<ParsedPage> pages = IntStream.range(0, 40).mapToObj(i -> new ParsedPage(Map.of(),
                "# Title " + i + "\n\nIntro paragraph " + i + ".\n\n## Section A\n\n- item one\n- item two " + i
                + "\n\n```java\ncode " + i + "\n```\n\n## Section B\n\n| a | b |\n|---|---|\n| " + i + " | x |\n")).toList();
        final List<List<Chunk>> expected = pages.stream().map(p -> chunker.chunk("P", p)).toList();
        final ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            for (int round = 0; round < 5; round++) {
                final List<Future<List<Chunk>>> futures = pages.stream()
                        .map(p -> pool.submit(() -> chunker.chunk("P", p))).toList();
                for (int i = 0; i < pages.size(); i++) {
                    assertEquals(expected.get(i), futures.get(i).get());
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void emptyBodyProducesZeroChunks() {
        ParsedPage page = new ParsedPage(java.util.Map.of(), "");
        List<Chunk> chunks = chunker.chunk("Empty", page);
        assertEquals(0, chunks.size());
    }

    @Test
    void singleShortParagraphProducesOneChunk() {
        String body = "This is a single short paragraph of prose "
                    + "intended to exercise the simplest happy path.";
        ParsedPage page = new ParsedPage(java.util.Map.of(), body);
        List<Chunk> chunks = chunker.chunk("Short", page);
        assertEquals(1, chunks.size());
        assertEquals(0, chunks.get(0).chunkIndex());
        assertEquals("Short", chunks.get(0).pageName());
        assertTrue(chunks.get(0).headingPath().isEmpty());
        assertTrue(chunks.get(0).text().contains("single short paragraph"));
        assertTrue(chunks.get(0).charCount() > 0);
        assertTrue(chunks.get(0).tokenCountEstimate() > 0);
        assertNotNull(chunks.get(0).contentHash());
    }

    @Test
    void threeShortSectionsProduceThreeChunksWithHeadingPaths() {
        String body = """
            # Top Title

            ## First Section

            Alpha paragraph with enough words to count as a real chunk of prose.

            ## Second Section

            Bravo paragraph, also substantive enough to be emitted on its own.

            ## Third Section

            Charlie paragraph — again, long enough to warrant emission.
            """;
        ParsedPage page = new ParsedPage(java.util.Map.of(), body);
        List<Chunk> chunks = chunker.chunk("Sections", page);
        assertEquals(3, chunks.size());
        assertEquals(List.of("Top Title", "First Section"), chunks.get(0).headingPath());
        assertEquals(List.of("Top Title", "Second Section"), chunks.get(1).headingPath());
        assertEquals(List.of("Top Title", "Third Section"), chunks.get(2).headingPath());
    }

    @Test
    void headingStackPopsOnShallowerHeading() {
        String body = """
            # One

            ## Two

            ### Three

            Leaf text sufficient to be emitted.

            ## TwoPrime

            Sibling text also long enough to warrant emission.
            """;
        ParsedPage page = new ParsedPage(java.util.Map.of(), body);
        List<Chunk> chunks = chunker.chunk("Pops", page);
        assertEquals(2, chunks.size());
        assertEquals(List.of("One", "Two", "Three"), chunks.get(0).headingPath());
        assertEquals(List.of("One", "TwoPrime"), chunks.get(1).headingPath());
    }

    @Test
    void headingWithInlineMarkupPreservesFullTitle() {
        String body = """
            # Top

            ## First *emphasized* Section

            Body paragraph under the emphasized-title section, long enough to be emitted as its own chunk.
            """;
        ParsedPage page = new ParsedPage(java.util.Map.of(), body);
        List<Chunk> chunks = chunker.chunk("Inline", page);
        assertEquals(1, chunks.size());
        assertEquals(2, chunks.get(0).headingPath().size());
        assertEquals("Top", chunks.get(0).headingPath().get(0));
        String second = chunks.get(0).headingPath().get(1);
        assertTrue(second.contains("First"), "title contains First: " + second);
        assertTrue(second.contains("emphasized"), "title contains emphasized: " + second);
        assertTrue(second.contains("Section"), "title contains Section: " + second);
    }

    @Test
    void oversizedParagraphIsSplitOnSentenceBoundaries() {
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 80; i++) {
            big.append("Sentence number ").append(i).append(" filler text. ");
        }
        ParsedPage page = new ParsedPage(java.util.Map.of(), big.toString());
        List<Chunk> chunks = chunker.chunk("Big", page);
        assertTrue(chunks.size() > 1, "expected multiple chunks, got " + chunks.size());
        for (Chunk c : chunks) {
            assertTrue(c.tokenCountEstimate() <= 512,
                "chunk " + c.chunkIndex() + " exceeds max: " + c.tokenCountEstimate());
        }
    }

    @Test
    void fencedCodeBlockIsAtomicEvenIfOversized() {
        StringBuilder body = new StringBuilder("# Title\n\n```\n");
        for (int i = 0; i < 200; i++) {
            body.append("public int x").append(i).append(" = ").append(i).append(";\n");
        }
        body.append("```\n");
        ParsedPage page = new ParsedPage(java.util.Map.of(), body.toString());
        List<Chunk> chunks = chunker.chunk("Code", page);
        assertEquals(1, chunks.size());
        assertTrue(chunks.get(0).text().contains("public int x0 = 0;"));
        assertTrue(chunks.get(0).text().contains("public int x199 = 199;"));
    }

    @Test
    void subFloorFragmentMergesForwardAndAdoptsDestinationHeading() {
        // A sub-floor fragment ('Tiny.') must NOT become its own tiny chunk, and must
        // NOT steal the next section's heading. It merges into 'Real' and adopts the
        // 'Real' heading, so the dominant section stays findable and no fragment chunk
        // is emitted.
        String body = """
            ## Stub

            Tiny.

            ## Real

            This paragraph has plenty of real content to ensure we cross the min
            threshold on merge and emit a single well-formed chunk.
            """;
        ParsedPage page = new ParsedPage(java.util.Map.of(), body);
        List<Chunk> chunks = flooredChunker.chunk("Merge", page);
        assertEquals(1, chunks.size(), "the sub-floor 'Stub' fragment merges into 'Real'");
        assertEquals(List.of("Real"), chunks.get(0).headingPath(),
                     "merged chunk adopts the destination ('Real') heading, not 'Stub'");
        assertTrue(chunks.get(0).text().contains("plenty of real content"));
        assertTrue(chunks.get(0).text().contains("Tiny."), "fragment content is absorbed, not dropped");
    }

    @Test
    void firstH2AfterShortPreambleIsFindableUnderItsOwnHeading() {
        // Regression for the live OllamaSetup defect: a short H1 preamble followed by
        // the first H2 ('Hardware Sizing') must leave the vRAM content findable under
        // the 'Hardware Sizing' heading_path, never absorbed under the bare H1 path.
        // (Here the sub-floor preamble merges INTO Hardware Sizing and adopts its heading.)
        String body = """
            # Deploying Ollama

            Ollama runs models locally.

            ## Hardware Sizing

            A 7B model needs roughly 8GB of vRAM; quantization lowers that. Plan
            capacity around the largest model you intend to keep resident.
            """;
        ParsedPage page = new ParsedPage(java.util.Map.of(), body);
        List<Chunk> chunks = flooredChunker.chunk("OllamaSetup", page);
        boolean hardwareSizingFindable = chunks.stream().anyMatch(c ->
            c.headingPath().equals(List.of("Deploying Ollama", "Hardware Sizing"))
            && c.text().contains("vRAM"));
        assertTrue(hardwareSizingFindable,
            "the vRAM content must be findable under the 'Hardware Sizing' heading_path, "
            + "not absorbed into the H1 preamble chunk");
        // And it must NOT appear under the bare H1 path.
        assertFalse(chunks.stream().anyMatch(c ->
            c.headingPath().equals(List.of("Deploying Ollama")) && c.text().contains("vRAM")),
            "vRAM content must not be mis-attributed to the bare H1 heading");
    }

    @Test
    void realShortSectionAtOrAboveFloorStaysStandalone() {
        // Heading fidelity for real-but-short sections: a section at/above the floor
        // keeps its own heading_path and does not merge into a sibling.
        String body = """
            ## Alpha

            Alpha holds a genuinely real short section whose body comfortably clears
            the fragment floor on its own merits here.

            ## Beta

            Beta likewise carries its own substantive body text that clears the floor
            and therefore stands as its own independent chunk.
            """;
        ParsedPage page = new ParsedPage(java.util.Map.of(), body);
        List<Chunk> chunks = flooredChunker.chunk("AB", page);
        assertEquals(2, chunks.size(), "two above-floor sections must not merge");
        assertEquals(List.of("Alpha"), chunks.get(0).headingPath());
        assertEquals(List.of("Beta"), chunks.get(1).headingPath());
    }

    @Test
    void pluginMarkupIsPreservedVerbatim() {
        String body = "[{Plugin}] then some prose of reasonable length to be emitted.";
        ParsedPage page = new ParsedPage(java.util.Map.of(), body);
        List<Chunk> chunks = chunker.chunk("Plugin", page);
        assertEquals(1, chunks.size());
        assertTrue(chunks.get(0).text().contains("[{Plugin}]"));
    }

    @Test
    void bulletListStaysAtomicUnderBudget() {
        String body = """
            # Options

            - `--force` bypasses the safety check
            - `--dry-run` prints actions without executing
            - `--verbose` emits debug-level logging
            - `--output` sets the output path
            - `--help` shows this usage message
            """;
        ParsedPage page = new ParsedPage(java.util.Map.of(), body);
        List<Chunk> chunks = chunker.chunk("Opts", page);
        assertEquals(1, chunks.size(), "small list should survive as one chunk");
        String text = chunks.get(0).text();
        assertTrue(text.contains("--force"), text);
        assertTrue(text.contains("--help"), "last item present: " + text);
    }

    @Test
    void orderedListStaysAtomicUnderBudget() {
        String body = """
            ## Steps

            1. Create the database schema.
            2. Build the WAR file with maven.
            3. Copy it into the tomcat webapps directory.
            4. Start tomcat and wait for the deploy to finish.
            5. Verify the admin panel loads at port 8080.
            """;
        ParsedPage page = new ParsedPage(java.util.Map.of(), body);
        List<Chunk> chunks = chunker.chunk("Steps", page);
        assertEquals(1, chunks.size());
        assertTrue(chunks.get(0).text().contains("1."));
        assertTrue(chunks.get(0).text().contains("5."));
    }

    @Test
    void oversizedListFallsThroughToSplit() {
        // Build a bulleted list large enough to exceed maxTokens*4 (512*4 = 2048
        // tokens ≈ 8192 chars). Each item ~80 chars, so 160 items clears the
        // threshold with margin.
        StringBuilder body = new StringBuilder("## Long\n\n");
        for (int i = 0; i < 160; i++) {
            body.append("- item ").append(i)
                .append(" with enough filler prose on the line to push the bytes.\n");
        }
        ParsedPage page = new ParsedPage(java.util.Map.of(), body.toString());
        List<Chunk> chunks = chunker.chunk("Huge", page);
        assertTrue(chunks.size() > 1,
            "oversize list should split; got " + chunks.size() + " chunks");
        for (Chunk c : chunks) {
            assertTrue(c.tokenCountEstimate() <= 512,
                "chunk " + c.chunkIndex() + " exceeds max: " + c.tokenCountEstimate());
        }
    }

    @Test
    void contentHashIsDeterministicAndSensitiveToHeadingPath() {
        String body = "## A\n\nSame body text repeated across two sections.\n\n"
                    + "## B\n\nSame body text repeated across two sections.\n";
        ParsedPage page = new ParsedPage(java.util.Map.of(), body);
        List<Chunk> chunks = chunker.chunk("Hash", page);
        assertEquals(2, chunks.size());
        assertNotEquals(chunks.get(0).contentHash(), chunks.get(1).contentHash(),
            "identical body text under different headings must hash differently");

        List<Chunk> again = chunker.chunk("Hash", page);
        assertEquals(chunks.get(0).contentHash(), again.get(0).contentHash());
        assertEquals(chunks.get(1).contentHash(), again.get(1).contentHash());
    }

    @Test
    void overlapPrependsPreviousChunksTailToNextSameSectionChunk() {
        // overlap=10 tokens (40 chars). A long single-section body splits into multiple
        // chunks; each chunk after the first must begin with the prior chunk's 40-char tail.
        final ContentChunker overlapping =
            new ContentChunker(new ContentChunker.Config(40, 8, 0, 10));
        final String body = "# H\n\n" + "Alpha sentence number here is present. ".repeat(20);
        ParsedPage page = new ParsedPage(java.util.Map.of(), body);
        List<Chunk> chunks = overlapping.chunk("Ov", page);
        assertTrue(chunks.size() >= 2, "expected the long section to split, got " + chunks.size());

        // Re-chunk with overlap OFF to recover the un-overlapped first chunk text.
        final ContentChunker plain = new ContentChunker(new ContentChunker.Config(40, 8, 0, 0));
        List<Chunk> noOv = plain.chunk("Ov", page);
        final String first = noOv.get(0).text();
        final String second = chunks.get(1).text();
        final String tail = second.substring(0, second.indexOf("\n\n"));
        assertFalse(tail.isEmpty(), "a clean overlap tail was expected");
        assertTrue(first.endsWith(tail), "second chunk must start with a tail of the first chunk");
        assertTrue(tail.length() <= 40, "the overlap is never longer than configured");
        assertTrue(tail.startsWith("Alpha") || tail.startsWith("sentence") || tail.startsWith("number")
            || tail.startsWith("here") || tail.startsWith("is") || tail.startsWith("present"),
            "the tail starts at a word boundary: " + tail);
        // And overlap must not change the FIRST chunk.
        assertEquals(noOv.get(0).text(), chunks.get(0).text(), "first chunk is unchanged by overlap");
    }

    private static List<Chunk> overlapOf(final String prev, final int overlapTokens) {
        return ChunkOverlap.apply(List.of(ChunkFactory.build("P", 0, List.of("H"), prev),
                                          ChunkFactory.build("P", 1, List.of("H"), "NEXT")), overlapTokens);
    }

    @Test
    void overlapTailStartsAfterTheFirstParagraphBreakInTheTail() {
        // the last 28 chars are "x jumps\n\nover the lazy dog." -- the tail starts after the blank line
        final List<Chunk> out = overlapOf("The quick brown fox jumps\n\nover the lazy dog.", 7);
        assertEquals("over the lazy dog.\n\nNEXT", out.get(1).text());
    }

    @Test
    void overlapTailNeverStartsAtASingleLineBreak() {
        // Hard-wrapped prose: a lone line break is the middle of a sentence, not a clean start.
        final List<Chunk> out = overlapOf("The quick brown fox jumps\nover the lazy dog", 5);
        assertEquals("NEXT", out.get(1).text());
    }

    @Test
    void overlapTailWithoutParagraphBreakStartsAfterTheFirstSentenceEnd() {
        // the last 32 chars are "mma delta. Epsilon zeta eta theta"
        final List<Chunk> out = overlapOf("alpha beta gamma delta. Epsilon zeta eta theta", 8);
        assertEquals("Epsilon zeta eta theta\n\nNEXT", out.get(1).text());
    }

    @Test
    void overlapTailWithNeitherParagraphNorSentenceAddsNoOverlap() {
        final List<Chunk> out = overlapOf("abcdefghijklmnopqrst uvwxyz0123456789", 8);
        assertEquals("NEXT", out.get(1).text());
    }

    @Test
    void overlapNeverStartsInsideATable() {
        // A tail that opens on a table row would be a row with no header.
        assertEquals("", ChunkOverlap.cleanTail("| a | b |\n|---|---|\n| one. two | three |\n| four | five |", 30));
    }

    @Test
    void overlapKeepsAWholePreviousChunkThatFitsTheWindow() {
        final List<Chunk> out = overlapOf("short whole chunk", 50);
        assertEquals("short whole chunk\n\nNEXT", out.get(1).text());
    }

    @Test
    void overlapZeroIsAnExactNoOp() {
        final ContentChunker plain = new ContentChunker(new ContentChunker.Config(40, 8, 0, 0));
        final String body = "# H\n\n" + "Alpha sentence number here is present. ".repeat(20);
        ParsedPage page = new ParsedPage(java.util.Map.of(), body);
        // overlap=0 must produce the same chunk count + texts as before the feature existed.
        List<Chunk> chunks = plain.chunk("Ov", page);
        assertTrue(chunks.size() >= 2);
        for (int i = 1; i < chunks.size(); i++) {
            assertFalse(chunks.get(i).text().startsWith(chunks.get(i - 1).text()
                .substring(Math.max(0, chunks.get(i - 1).text().length() - 40))),
                "overlap=0 must not prepend any tail");
        }
    }

    @Test
    void accessRuleDirectivesNeverReachChunkText() {
        final String body = "[{ALLOW view All}]\n[{ALLOW edit leak-probe@example.test}]\n\n# Title\n\n"
                + "Public prose about the topic.\n\n## Notes\n\nUse `[{ALLOW edit Bob}]` to restrict a page.\n";
        final List<Chunk> chunks = chunker.chunk("AclPage", new ParsedPage(Map.of(), body));

        assertFalse(chunks.isEmpty());
        for (final Chunk c : chunks) {
            assertFalse(c.text().contains("leak-probe@example.test"), c.text());
            assertFalse(c.text().contains("[{ALLOW view All}]"), c.text());
        }
        assertTrue(chunks.stream().anyMatch(c -> c.text().contains("Public prose")));
        assertTrue(chunks.stream().anyMatch(c -> c.text().contains("`[{ALLOW edit Bob}]`")),
                "a documentation example inside a code span is page content and stays");
    }

    @Test
    void leadingDirectivesLeaveTheChunksExactlyAsIfTheyWereNeverThere() {
        final String clean = "# Title\n\nPublic prose about the topic.\n\n## Notes\n\nMore prose.\n";
        final String withRules = "[{ALLOW view All}]()\n[{ALLOW edit leak-probe@example.test}]\n\n" + clean;
        assertEquals(chunker.chunk("P", new ParsedPage(Map.of(), clean)),
                     chunker.chunk("P", new ParsedPage(Map.of(), withRules)));
    }

    @Test
    void aDirectiveWrappedOverSeveralLinesNeverReachesChunkText() {
        // The renderer reads a link label that spans lines; the enforcement scanner does not match it. Hide it anyway.
        final String body = "[{ALLOW view All}]\n[{ALLOW edit alice@example.test,\n bob@example.test}]\n\n# Title\n\n"
                + "Public prose about the topic.\n";
        final List<Chunk> chunks = chunker.chunk("WrappedAclPage", new ParsedPage(Map.of(), body));

        assertFalse(chunks.isEmpty());
        for (final Chunk c : chunks) {
            assertFalse(c.text().contains("alice@example.test"), c.text());
            assertFalse(c.text().contains("bob@example.test"), c.text());
        }
        assertTrue(chunks.stream().anyMatch(c -> c.text().contains("Public prose")));
    }

    @Test
    void blockMarkersDoNotChangeChunkTextOrHash() {
        final List<Chunk> plain = chunker.chunk("P", new ParsedPage(Map.of(), "Para\n"));
        final List<Chunk> marked = chunker.chunk("P", new ParsedPage(Map.of(), "Para ^abc\n"));
        assertEquals(1, marked.size());
        assertEquals(plain.get(0).text(), marked.get(0).text());
        assertEquals(plain.get(0).contentHash(), marked.get(0).contentHash());
        assertFalse(marked.get(0).text().contains("^abc"));
    }

    @Test
    void commentsNeverReachChunkText() {
        final List<Chunk> chunks = chunker.chunk("P", new ParsedPage(Map.of(), "Visible prose %%secret note%% continues.\n"));
        assertEquals(1, chunks.size());
        assertFalse(chunks.get(0).text().contains("secret"), chunks.get(0).text());
        assertTrue(chunks.get(0).text().contains("Visible prose"));
    }

    private static final String LONG_PROSE = "This introductory paragraph carries a good many words so that its estimated token count sits "
            + "comfortably above the merge forward threshold of the test chunker configuration in use here.";

    @Test
    void shortCaptionStaysWithFollowingFencedCode() {
        final List<Chunk> chunks = chunker.chunk("P", new ParsedPage(Map.of(),
            "# T\n\nReturns:\n\n```json\n{\"ok\": true}\n```\n\n" + LONG_PROSE + "\n"));
        assertEquals(2, chunks.size(), chunks.toString());
        assertTrue(chunks.get(0).text().startsWith("Returns:\n\n```json"), chunks.get(0).text());
        assertTrue(chunks.get(0).text().contains("\"ok\""));
        assertFalse(chunks.get(1).text().contains("Returns:"), chunks.get(1).text());
        assertTrue(chunks.get(1).text().contains("introductory paragraph"));
    }

    /**
     * The chunker's parser has no tables extension, so a Markdown table is an ordinary paragraph and never
     * reaches the atomic path; a list is the other atomic block that can follow a caption.
     */
    @Test
    void shortCaptionStaysWithFollowingList() {
        final List<Chunk> chunks = chunker.chunk("P", new ParsedPage(Map.of(),
            "# T\n\nFields:\n\n- alpha\n- beta\n\n" + LONG_PROSE + "\n"));
        assertEquals(2, chunks.size(), chunks.toString());
        assertTrue(chunks.get(0).text().startsWith("Fields:\n\n- alpha"), chunks.get(0).text());
        assertFalse(chunks.get(1).text().contains("Fields:"), chunks.get(1).text());
    }

    @Test
    void subFloorFragmentFromPreviousHeadingMergesWithAtomicBlockUnderNewHeading() {
        final List<Chunk> chunks = flooredChunker.chunk("P", new ParsedPage(Map.of(),
            "# A\n\nTiny.\n\n## B\n\n```sh\nls\n```\n"));
        assertEquals(1, chunks.size(), chunks.toString());
        assertEquals(List.of("A", "B"), chunks.get(0).headingPath());
        // The whole section 'A' was a sub-floor fragment, so its heading title labels it as it moves forward.
        assertTrue(chunks.get(0).text().startsWith("A: Tiny.\n\n```sh"), chunks.get(0).text());
    }

    @Test
    void pendingAtOrAboveThresholdIsEmittedSeparatelyFromAtomicBlock() {
        final List<Chunk> chunks = chunker.chunk("P", new ParsedPage(Map.of(),
            "# T\n\n" + LONG_PROSE + "\n\n```sh\nls\n```\n"));
        assertEquals(2, chunks.size(), chunks.toString());
        assertFalse(chunks.get(0).text().contains("```"), chunks.get(0).text());
        assertTrue(chunks.get(1).text().startsWith("```sh"), chunks.get(1).text());
    }

    @Test
    void atomicBlockWithNothingPendingIsEmittedAlone() {
        final List<Chunk> chunks = chunker.chunk("P", new ParsedPage(Map.of(),
            "# T\n\n```sh\nls\n```\n\n" + LONG_PROSE + "\n"));
        assertEquals(2, chunks.size(), chunks.toString());
        assertEquals("```sh\nls\n```", chunks.get(0).text());
    }

    private final ContentChunker captionChunker = new ContentChunker(new ContentChunker.Config(512, 20, 10, 0));

    @Test
    void subFloorTrailingTextJoinsTheLastChunkOfItsOwnSectionNotTheNextHeading() {
        final List<Chunk> chunks = captionChunker.chunk("P", new ParsedPage(Map.of(),
            "# T\n\n## A\n\n```sh\nls\n```\n\nShort tail.\n\n## B\n\n" + LONG_PROSE + "\n"));
        assertEquals(2, chunks.size(), chunks.toString());
        assertEquals(List.of("T", "A"), chunks.get(0).headingPath());
        assertEquals("```sh\nls\n```\n\nShort tail.", chunks.get(0).text());
        assertEquals(List.of("T", "B"), chunks.get(1).headingPath());
        assertFalse(chunks.get(1).text().contains("Short tail."), chunks.get(1).text());
    }

    @Test
    void subFloorTrailingTextAtEndOfPageJoinsTheLastChunkOfItsSection() {
        final List<Chunk> chunks = captionChunker.chunk("P", new ParsedPage(Map.of(),
            "# T\n\n```sh\nls\n```\n\nShort tail.\n"));
        assertEquals(1, chunks.size(), chunks.toString());
        assertEquals("```sh\nls\n```\n\nShort tail.", chunks.get(0).text());
    }

    @Test
    void wholeSectionFragmentCarriesItsHeadingTitleWhenItMergesForward() {
        final List<Chunk> chunks = captionChunker.chunk("P", new ParsedPage(Map.of(),
            "# T\n\n## Stub\n\nTiny.\n\n## B\n\n" + LONG_PROSE + "\n"));
        assertEquals(1, chunks.size(), chunks.toString());
        assertEquals(List.of("T", "B"), chunks.get(0).headingPath());
        final String text = chunks.get(0).text();
        assertTrue(text.startsWith("Stub: Tiny."), text);
        // Paragraph separators inside a merged chunk keep the source's own line ends, so only order is asserted.
        assertTrue(text.indexOf(LONG_PROSE.substring(0, 20)) > text.indexOf("Stub: Tiny."), text);
        assertEquals(1, text.split("Stub: ", -1).length - 1, "labelled once: " + text);
    }

    @Test
    void shortLastParagraphAfterALongOneStaysWithTheFollowingAtomicBlock() {
        final List<Chunk> chunks = chunker.chunk("P", new ParsedPage(Map.of(),
            "# T\n\n" + LONG_PROSE + "\n\nREST surface:\n\n```sh\nls\n```\n"));
        assertEquals(2, chunks.size(), chunks.toString());
        assertEquals(LONG_PROSE, chunks.get(0).text());
        assertEquals("REST surface:\n\n```sh\nls\n```", chunks.get(1).text());
    }

    @Test
    void overlapNeverCarriesFencedCodeIntoTheNextChunk() {
        // A tail cut inside a fenced block would hand the next chunk a closing fence with no opening one.
        assertEquals("", ChunkOverlap.cleanTail("intro words here\n```sh\nls -la\ncat file\n```", 20));
        // A previous chunk that is a whole fenced block is not repeated in front of the prose after it.
        assertEquals("", ChunkOverlap.cleanTail("```sh\nls\n```", 400));
        // Prose after the last fence is still carried.
        assertEquals("After the code.", ChunkOverlap.cleanTail("```sh\nls\n```\n\nAfter the code.", 400));
        assertEquals("After the code.", ChunkOverlap.cleanTail("~~~\nls\n~~~\nAfter the code.", 400));
    }
}
