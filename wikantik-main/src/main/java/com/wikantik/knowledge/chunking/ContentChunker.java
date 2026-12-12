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
     *       section's own short blocks together until the section ends. When an
     *       atomic block (code, table, list) arrives while such text is held, the held
     *       text (typically the caption introducing the block) and the block are
     *       emitted as ONE chunk under the current heading path; held text at or above
     *       the threshold is emitted on its own first and the block stands alone, except that
     *       when the held text's LAST paragraph is itself below the threshold (a caption), only
     *       the paragraphs before it are emitted alone and the caption stays with the block.</li>
     *   <li>{@code fragmentFloorTokens} — the cross-section floor. A section whose
     *       whole text is below this is treated as a fragment: instead of becoming
     *       its own (tiny, noisy) chunk it merges forward into the NEXT section and
     *       adopts that section's heading_path, so the dominant section stays
     *       findable and we don't emit sub-floor fragments. The fragment is prefixed
     *       with its own heading title ("Title: text") so its label is not lost. A section
     *       at/above the floor always stands alone under its own heading (heading
     *       fidelity). Sub-floor text left at the end of a section that already emitted a
     *       chunk is NOT carried forward: it is appended to that section's last chunk, so a
     *       trailing sentence never opens the next heading's chunk.
     *       Must be {@code <= mergeForwardTokens}.</li>
     *   <li>{@code overlapTokens} — sliding-window overlap. After chunking, each
     *       chunk's tail (this many tokens) is prepended to the next chunk under the
     *       same heading_path, so a boundary-straddling fact appears whole in one
     *       chunk. The tail is cut at a clean boundary (line break, sentence end or
     *       whitespace) so it may be shorter than configured, never longer.
     *       {@code 0} disables overlap (the historical behaviour).</li>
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
                final List<String> sectionPath = HeadingPaths.path(headingStack);
                flushBlocks(pageName, chunkIndex, sectionPath, state, out);
                // Heading fidelity at the boundary: a section at/above the fragment
                // floor is emitted here under its OWN heading_path (so it can't steal
                // the next section's heading — the OllamaSetup/AgentMemory defect). A
                // sub-floor fragment is left held; it merges into the next section and
                // adopts that heading (see flushBlocks), so we never emit a tiny chunk.
                emitSectionAtBoundary(pageName, chunkIndex, sectionPath, state, out);
                state.startSection();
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
            if (!text.isEmpty() && !state.appendToSectionChunk(out, text)) {
                List<String> hp = state.pendingHeadingPath != null
                    ? state.pendingHeadingPath
                    : HeadingPaths.path(headingStack);
                state.emit(pageName, chunkIndex, hp, out, text);
            }
            state.clearPending();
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
     * {@code lastParagraphStart} is the offset in {@code pending} where its last paragraph begins (so a
     * caption can be split from the paragraphs before it); {@code sectionStart} is where the CURRENT
     * section's own text begins (text before it is a fragment carried forward from an earlier section);
     * {@code lastChunkIndex} is the position in the output of the most recent chunk emitted in the current
     * section, or -1 when the section has emitted none.
     */
    @SuppressWarnings( "PMD.AvoidStringBufferField" ) // State is constructed per chunking pass and discarded; no long-lived owner.
    private static final class State {
        final List<Node> blocks = new ArrayList<>();
        final StringBuilder pending = new StringBuilder();
        List<String> pendingHeadingPath;
        int lastParagraphStart;
        int sectionStart;
        int lastChunkIndex = -1;

        void clearPending() {
            pending.setLength(0);
            pendingHeadingPath = null;
            lastParagraphStart = 0;
            sectionStart = 0;
        }

        /** Adds a chunk to the output and remembers it as the current section's most recent one. */
        void emit(String pageName, int[] idx, List<String> headingPath, List<Chunk> out, String text) {
            out.add(ChunkFactory.build(pageName, idx[0]++, headingPath, text));
            lastChunkIndex = out.size() - 1;
        }

        /**
         * Appends {@code text} (a short trailing fragment) to the most recent chunk of the current section, if it
         * has emitted one, so the fragment stays under its own heading instead of opening the next section's chunk.
         */
        boolean appendToSectionChunk(List<Chunk> out, String text) {
            if (lastChunkIndex < 0) {
                return false;
            }
            final Chunk last = out.get(lastChunkIndex);
            out.set(lastChunkIndex, ChunkFactory.build(last.pageName(), last.chunkIndex(), last.headingPath(),
                    last.text() + "\n\n" + text));
            return true;
        }

        /** Prefixes this section's own held text (not a fragment carried from before it) with its heading title. */
        void labelHeldFragment(List<String> sectionPath) {
            if (sectionPath.isEmpty() || pending.substring(sectionStart).isBlank()) {
                return;
            }
            final String label = sectionPath.get(sectionPath.size() - 1) + ": ";
            pending.insert(sectionStart, label);
            lastParagraphStart += label.length();
        }

        /** A new heading starts a new section: it has emitted nothing yet and owns the text held from here on. */
        void startSection() {
            lastChunkIndex = -1;
            sectionStart = pending.length();
        }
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
                emitAtomic(pageName, idx, headingPath, state, out, blockText, blockTokens);
                continue;
            }

            if (blockTokens > config.maxTokens()) {
                emitPending(pageName, idx, headingPath, state, out);
                for (String sentenceChunk : SentenceSplitter.split(blockText, config.maxTokens())) {
                    state.emit(pageName, idx, headingPath, out, sentenceChunk.strip());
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
            state.lastParagraphStart = state.pending.length();
            state.pending.append(blockText).append("\n\n");
        }
        state.blocks.clear();
        // At end of a section flush, attempt to emit whatever's pending. If
        // it's below mergeForwardTokens it stays in the buffer for merge-forward.
        emitPending(pageName, idx, headingPath, state, out);
    }

    /**
     * Emits an atomic block. Text still held after {@code emitPending} is below
     * {@code mergeForwardTokens}: a caption or fragment introducing this block. It is emitted
     * in the same chunk so the block stays labelled.
     */
    private void emitAtomic(String pageName, int[] idx, List<String> headingPath, State state,
                            List<Chunk> out, String blockText, int blockTokens) {
        if (!splitCaptionFromPending(pageName, idx, headingPath, state, out)) {
            emitPending(pageName, idx, headingPath, state, out);
        }
        if (blockTokens > config.maxTokens() * 2) {
            LOG.debug("Atomic block exceeds 2x max ({} tokens) on page {}", blockTokens, pageName);
        }
        final String held = state.pending.toString().strip();
        final String atomicText = held.isEmpty() ? blockText.strip() : held + "\n\n" + blockText.strip();
        state.clearPending();
        state.emit(pageName, idx, headingPath, out, atomicText);
    }

    /**
     * Pending text at/above {@code mergeForwardTokens} would be emitted alone, cutting a short last paragraph
     * (a caption such as "Response:") from the atomic block it introduces. When that last paragraph is itself
     * below the threshold, the paragraphs before it are emitted as their own chunk and the caption stays pending,
     * to be emitted with the block. Returns {@code false} (nothing done) when the rule does not apply.
     */
    private boolean splitCaptionFromPending(String pageName, int[] idx, List<String> headingPath, State state,
                                            List<Chunk> out) {
        final int at = state.lastParagraphStart;
        if (at <= 0 || at >= state.pending.length()
                || estimateTokens(state.pending.toString().strip()) < config.mergeForwardTokens()
                || estimateTokens(state.pending.substring(at).strip()) >= config.mergeForwardTokens()) {
            return false;
        }
        final String rest = state.pending.substring(0, at).strip();
        final String caption = state.pending.substring(at);
        final List<String> hp = state.pendingHeadingPath != null ? state.pendingHeadingPath : headingPath;
        state.clearPending();
        state.pending.append(caption);
        if (!rest.isEmpty()) {
            state.emit(pageName, idx, hp, out, rest);
        }
        return true;
    }

    private void emitPending(String pageName, int[] idx, List<String> fallbackHeadingPath,
                             State state, List<Chunk> out) {
        String text = state.pending.toString().strip();
        if (text.isEmpty()) {
            state.clearPending();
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
        state.clearPending();
        state.emit(pageName, idx, hp, out, text);
    }

    /**
     * Called at each heading boundary. If the held buffer is at/above the fragment
     * floor it is emitted under its own {@code pendingHeadingPath} (heading fidelity:
     * a real section stands alone and keeps its heading). If it is below the floor it
     * is a fragment: when its section already emitted a chunk it is appended to that
     * chunk; otherwise it is LEFT held, prefixed with its own heading title, so it merges
     * into the next section and adopts that section's heading (see {@code flushBlocks}).
     * No sub-floor fragment chunk is emitted.
     */
    private void emitSectionAtBoundary(String pageName, int[] idx, List<String> sectionPath, State state,
                                       List<Chunk> out) {
        String text = state.pending.toString().strip();
        if (text.isEmpty()) {
            state.clearPending();
            return;
        }
        if (estimateTokens(text) < config.fragmentFloorTokens()) {
            if (state.appendToSectionChunk(out, text)) {
                state.clearPending();
            } else {
                state.labelHeldFragment(sectionPath);
            }
            return; // sub-floor fragment: appended to its section's chunk, or held for merge-forward
        }
        List<String> hp = state.pendingHeadingPath != null ? state.pendingHeadingPath : List.of();
        state.clearPending();
        state.emit(pageName, idx, hp, out, text);
    }
}
