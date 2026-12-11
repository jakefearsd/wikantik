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

import com.wikantik.parser.markdown.ReaderText;
import com.vladsch.flexmark.ast.BulletList;
import com.vladsch.flexmark.ast.FencedCodeBlock;
import com.vladsch.flexmark.ast.Heading;
import com.vladsch.flexmark.ast.OrderedList;
import com.vladsch.flexmark.parser.Parser;
import com.wikantik.parser.markdown.FlexmarkParsers;
import com.vladsch.flexmark.util.ast.Node;
import com.wikantik.api.frontmatter.ParsedPage;
import com.wikantik.auth.acl.AclDirectiveText;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

public class ContentChunker {

    private static final Logger LOG = LogManager.getLogger(ContentChunker.class);
    /** Built once: building a flexmark parser costs more than parsing a typical page, and parse() is thread-safe. */
    private static final Parser PARSER = FlexmarkParsers.builder().build();

    /**
     * Flexmark's tables extension is optional — cache the probe so we don't
     * attempt the classpath lookup (and log about it) on every block.
     */
    private static final Class<?> TABLE_BLOCK_CLASS = loadTableBlockClass();

    private static Class<?> loadTableBlockClass() {
        try {
            return Class.forName("com.vladsch.flexmark.ext.tables.TableBlock");
        } catch (ClassNotFoundException e) {
            LOG.info("Flexmark tables extension not on classpath — table blocks will "
                    + "fall through the non-atomic budget path: {}", e.getMessage());
            return null;
        }
    }

    /**
     * Chunker tuning. Only two knobs actually change behaviour:
     * <ul>
     *   <li>{@code maxTokens} — hard upper bound on a non-atomic chunk's size.
     *       When appending a block would exceed this, the current buffer is
     *       emitted first. Oversized atomic blocks (code/tables/lists within
     *       budget) pass through intact; oversized paragraphs fall back to
     *       sentence-level splitting.</li>
     *   <li>{@code mergeForwardTokens} — size below which a section's accumulated
     *       text is held inside a flush rather than emitted immediately. Keeps a
     *       section's own short blocks together until the section ends.</li>
     *   <li>{@code fragmentFloorTokens} — the cross-section floor. A section whose
     *       whole text is below this is treated as a fragment: instead of becoming
     *       its own (tiny, noisy) chunk it merges forward into the NEXT section and
     *       adopts that section's heading_path, so the dominant section stays
     *       findable and we don't emit sub-floor fragments. A section at/above the
     *       floor always stands alone under its own heading (heading fidelity).
     *       Must be {@code <= mergeForwardTokens}.</li>
     *   <li>{@code overlapTokens} — sliding-window overlap. After chunking, each
     *       chunk's tail (this many tokens) is prepended to the next chunk under the
     *       same heading_path, so a boundary-straddling fact appears whole in one
     *       chunk. {@code 0} disables overlap (the historical behaviour).</li>
     * </ul>
     *
     * <p>Earlier releases also exposed {@code targetTokens} and {@code
     * minTokens}. Those knobs were never wired to any behaviour in this class;
     * they have been removed to stop advertising levers that do nothing.</p>
     */
    public record Config(int maxTokens, int mergeForwardTokens, int fragmentFloorTokens,
                         int overlapTokens) {}

    private final Config config;

    public ContentChunker(Config config) {
        this.config = config;
    }

    /** Returns the {@link Config} this chunker was constructed with. */
    public Config config() { return config; }

    /** The page body exactly as it is parsed for chunking: access-rule directives removed, then trimmed. */
    static String chunkableBody(String body) {
        // ACL strip first, then block markers: the same order as the render path, so BlockIds parses the same text.
        final String derived = ReaderText.derivedBody(AclDirectiveText.strip(body));
        return derived == null ? "" : derived.strip();
    }

    public List<Chunk> chunk(String pageName, ParsedPage page) {
        // Access-rule directives name people by login and are not content: they never reach a chunk, so
        // never a search hit, a bundle section, an embedding or an extraction prompt. Producers hand over the body of
        // the stripped FULL text (AclDirectiveText.parseStripped), because enforcement is judged on the full text and
        // frontmatter can change which body regions are code; stripping the body again here is a last line of defence
        // for a producer that did not, and cannot bring a directive back.
        String body = chunkableBody(page.body());
        List<Chunk> out = new ArrayList<>();
        if (body.isEmpty()) {
            return out;
        }

        Node root = FlexmarkParsers.tryParse(PARSER, body, "chunking of " + pageName);
        if (root == null) {
            // A degraded parse is not an empty page: fail this page's chunking so its existing chunks are kept and the
            // failure is counted, instead of replacing them with nothing.
            throw new IllegalStateException("page '" + pageName + "' cannot be chunked: its Markdown nests too deeply or exhausted the parse budget");
        }

        // Within a section, short blocks merge forward into one chunk. Across a
        // heading boundary they MUST NOT — each chunk's heading_path has to match
        // the section its content came from, or the later section is unfindable by
        // its own heading and any citation to it is mis-anchored.
        Deque<String> headingStack = new ArrayDeque<>();
        State state = new State();
        int[] chunkIndex = {0};

        for (Node child : root.getChildren()) {
            if (child instanceof Heading heading) {
                // Flush any accumulated blocks under the *current* heading path
                // before we shift into the new heading.
                flushBlocks(pageName, chunkIndex, HeadingPaths.path(headingStack), state, out);
                // Heading fidelity at the boundary: a section at/above the fragment
                // floor is emitted here under its OWN heading_path (so it can't steal
                // the next section's heading — the OllamaSetup/AgentMemory defect). A
                // sub-floor fragment is left held; it merges into the next section and
                // adopts that heading (see flushBlocks), so we never emit a tiny chunk.
                emitSectionAtBoundary(pageName, chunkIndex, state, out);
                HeadingPaths.push(headingStack, heading.getLevel(), HeadingPaths.title(heading), "");
            } else {
                state.blocks.add(child);
            }
        }
        flushBlocks(pageName, chunkIndex, HeadingPaths.path(headingStack), state, out);
        // Final flush: emit any residual merge-forward buffer even if below threshold,
        // so tail content is never dropped.
        if (!state.pending.isEmpty()) {
            String text = state.pending.toString().strip();
            if (!text.isEmpty()) {
                List<String> hp = state.pendingHeadingPath != null
                    ? state.pendingHeadingPath
                    : HeadingPaths.path(headingStack);
                out.add(buildChunk(pageName, chunkIndex[0]++, hp, text));
            }
            state.pending.setLength(0);
            state.pendingHeadingPath = null;
        }
        return ChunkOverlap.apply(out, config.overlapTokens());
    }

    /**
     * Mutable accumulation state threaded across heading-boundary flushes.
     * {@code blocks} holds AST nodes waiting to be turned into chunks within the
     * current heading scope; {@code pending} holds already-rendered text whose
     * size was below {@code mergeForwardTokens} and is awaiting merge-forward
     * into the next block. {@code pendingHeadingPath} is the heading_path of the
     * section whose content is in the buffer. The buffer is force-emitted at every
     * heading boundary, so it only ever holds content from a single section — its
     * heading_path is always correct, never inherited from an earlier section.
     */
    @SuppressWarnings( "PMD.AvoidStringBufferField" ) // State is constructed per chunking pass and discarded; no long-lived owner.
    private static final class State {
        final List<Node> blocks = new ArrayList<>();
        final StringBuilder pending = new StringBuilder();
        List<String> pendingHeadingPath;
    }

    private int estimateTokens(String s) {
        return com.wikantik.util.TokenEstimator.estimate( s );
    }

    private boolean isAtomic(Node block) {
        if (block instanceof FencedCodeBlock) {
            return true;
        }
        if (block instanceof BulletList || block instanceof OrderedList) {
            // Keep lists intact when they're within a reasonable budget. Splitting
            // a bulleted API reference or ACL table mid-list fragments context that
            // the items only make sense as a group. If a list is pathologically
            // large (> maxTokens*4), fall through so the non-atomic path can split
            // it on item-terminating sentence boundaries rather than emit one
            // chunk larger than the embedder's window.
            return estimateTokens(block.getChars().toString()) <= config.maxTokens() * 4;
        }
        return TABLE_BLOCK_CLASS != null && TABLE_BLOCK_CLASS.isInstance(block);
    }

    private void flushBlocks(String pageName, int[] idx, List<String> headingPath,
                             State state, List<Chunk> out) {
        if (state.blocks.isEmpty()) {
            return;
        }

        for (Node block : state.blocks) {
            String blockText = block.getChars().toString();
            int blockTokens = estimateTokens(blockText);

            if (isAtomic(block)) {
                emitPending(pageName, idx, headingPath, state, out);
                if (blockTokens > config.maxTokens() * 2) {
                    LOG.debug("Atomic block exceeds 2x max ({} tokens) on page {}",
                              blockTokens, pageName);
                }
                out.add(buildChunk(pageName, idx[0]++, headingPath, blockText.strip()));
                continue;
            }

            if (blockTokens > config.maxTokens()) {
                emitPending(pageName, idx, headingPath, state, out);
                for (String sentenceChunk : SentenceSplitter.split(blockText, config.maxTokens())) {
                    out.add(buildChunk(pageName, idx[0]++, headingPath, sentenceChunk.strip()));
                }
                continue;
            }

            int pendingTokens = estimateTokens(state.pending.toString());
            if (pendingTokens + blockTokens > config.maxTokens()) {
                emitPending(pageName, idx, headingPath, state, out);
            }
            if (state.pending.length() == 0) {
                // First content landing in this pending buffer owns the heading_path.
                // Defensive copy: makes the contract local even if a future caller
                // forgets to pass an immutable list.
                state.pendingHeadingPath = List.copyOf(headingPath);
            } else if (!headingPath.equals(state.pendingHeadingPath)) {
                // A sub-floor fragment from a previous section is merging into THIS
                // section (real sections were already emitted at the boundary). Adopt
                // this destination heading so the dominant section stays findable.
                state.pendingHeadingPath = List.copyOf(headingPath);
            }
            state.pending.append(blockText).append("\n\n");
        }
        state.blocks.clear();
        // At end of a section flush, attempt to emit whatever's pending. If
        // it's below mergeForwardTokens it stays in the buffer for merge-forward.
        emitPending(pageName, idx, headingPath, state, out);
    }

    private void emitPending(String pageName, int[] idx, List<String> fallbackHeadingPath,
                             State state, List<Chunk> out) {
        String text = state.pending.toString().strip();
        if (text.isEmpty()) {
            state.pending.setLength(0);
            state.pendingHeadingPath = null;
            return;
        }
        if (estimateTokens(text) < config.mergeForwardTokens()) {
            // Below threshold — hold for merge-forward with the next block IN THE SAME
            // section. A heading boundary force-emits it first (see the main loop), so it
            // never merges across sections.
            return;
        }
        List<String> hp = state.pendingHeadingPath != null
            ? state.pendingHeadingPath
            : fallbackHeadingPath;
        out.add(buildChunk(pageName, idx[0]++, hp, text));
        state.pending.setLength(0);
        state.pendingHeadingPath = null;
    }

    /**
     * Called at each heading boundary. If the held buffer is at/above the fragment
     * floor it is emitted under its own {@code pendingHeadingPath} (heading fidelity:
     * a real section stands alone and keeps its heading). If it is below the floor it
     * is LEFT held, so it merges into the next section and adopts that section's
     * heading (see {@code flushBlocks}) — no sub-floor fragment chunk is emitted.
     */
    private void emitSectionAtBoundary(String pageName, int[] idx, State state, List<Chunk> out) {
        String text = state.pending.toString().strip();
        if (text.isEmpty()) {
            state.pending.setLength(0);
            state.pendingHeadingPath = null;
            return;
        }
        if (estimateTokens(text) < config.fragmentFloorTokens()) {
            return; // sub-floor fragment — hold for merge-forward into the next section
        }
        List<String> hp = state.pendingHeadingPath != null ? state.pendingHeadingPath : List.of();
        out.add(buildChunk(pageName, idx[0]++, hp, text));
        state.pending.setLength(0);
        state.pendingHeadingPath = null;
    }


    Chunk buildChunk(String pageName, int index, List<String> headingPath, String text) {
        return ChunkFactory.build(pageName, index, headingPath, text);
    }
}
