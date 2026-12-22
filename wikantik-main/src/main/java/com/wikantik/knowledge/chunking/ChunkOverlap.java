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

import java.util.ArrayList;
import java.util.List;

/**
 * Sliding-window overlap applied after chunking. Split out of {@link ContentChunker}; the overlapped text
 * feeds chunk hashes, so the arithmetic (4 chars per token, tail of the ORIGINAL previous text) is fixed. The tail is cut at a
 * clean boundary (line break, sentence end, whitespace; see {@link #cleanTail}), so it may be shorter than configured.
 */
final class ChunkOverlap {

    /** Token-to-character conversion of the overlap window; part of the hashed arithmetic, so fixed. */
    private static final int CHARS_PER_TOKEN = 4;

    private ChunkOverlap() {
    }

    /**
     * Prepends the tail of each chunk to the next chunk under the SAME heading_path, so a
     * fact that straddles a chunk boundary appears whole in at least one chunk. Each chunk's
     * tail is taken from the ORIGINAL (un-overlapped) text, so overlap does not compound.
     * Off when {@code overlapTokens <= 0}.
     */
    static List<Chunk> apply(List<Chunk> chunks, int overlapTokens) {
        final int overlapChars = overlapTokens * CHARS_PER_TOKEN;
        if (overlapChars <= 0 || chunks.size() < 2) {
            return chunks;
        }
        final List<Chunk> out = new ArrayList<>(chunks.size());
        out.add(chunks.get(0));
        for (int i = 1; i < chunks.size(); i++) {
            final Chunk prev = chunks.get(i - 1);
            final Chunk cur = chunks.get(i);
            if (!prev.headingPath().equals(cur.headingPath())) {
                out.add(cur);
                continue;
            }
            final String tail = cleanTail(prev.text(), overlapChars);
            out.add(tail.isEmpty() ? cur
                : ChunkFactory.build(cur.pageName(), cur.chunkIndex(), cur.headingPath(), tail + "\n\n" + cur.text()));
        }
        return out;
    }

    /**
     * The last {@code overlapChars} characters of {@code text}, moved forward to a clean start: just after the
     * first paragraph break (blank line) in the window, else just after the first sentence end (". ", "? ", "! ").
     * A window with neither yields {@code ""} (no overlap): a lone line break is the middle of a hard-wrapped
     * sentence, and a word boundary is the middle of one. A tail that would open on a table row is dropped. A text that fits
     * the window whole starts at a chunk start already. Fenced code is never carried over (see
     * {@link #afterLastFence}). Never longer than the window.
     */
    static String cleanTail(final String text, final int overlapChars) {
        if (text.length() <= overlapChars) {
            return afterLastFence(text);
        }
        final String window = text.substring(text.length() - overlapChars);
        final int paragraph = window.indexOf("\n\n");
        final int start = paragraph >= 0 ? paragraph + 2 : afterSentenceEnd(window);
        if (start == 0) {
            return "";
        }
        final String tail = afterLastFence(window.substring(start).strip());
        return startsInTable(tail) ? "" : tail;
    }

    /** True when the first line of {@code tail} is a table row: carried alone it would be a row with no header. */
    private static boolean startsInTable(final String tail) {
        final int lineEnd = tail.indexOf('\n');
        final String first = lineEnd < 0 ? tail : tail.substring(0, lineEnd);
        return first.stripLeading().startsWith("|") || first.contains(" | ");
    }

    /**
     * {@code tail} without anything up to and including its last code-fence line. Fenced code is never carried
     * into the next chunk: a tail cut inside a block would open with half of it and a closing fence, and a whole
     * block would be served twice. Unchanged when the tail holds no fence line.
     */
    private static String afterLastFence(final String tail) {
        int lineStart = 0;
        int afterFence = -1;
        while (lineStart <= tail.length()) {
            final int lineEnd = tail.indexOf('\n', lineStart);
            final String line = (lineEnd < 0 ? tail.substring(lineStart) : tail.substring(lineStart, lineEnd)).stripLeading();
            if (line.startsWith("```") || line.startsWith("~~~")) {
                afterFence = lineEnd < 0 ? tail.length() : lineEnd + 1;
            }
            if (lineEnd < 0) {
                break;
            }
            lineStart = lineEnd + 1;
        }
        return afterFence < 0 ? tail : tail.substring(afterFence).strip();
    }

    /** Index just past the first ". ", "? " or "! " in {@code s}, or 0 when there is none. */
    private static int afterSentenceEnd(final String s) {
        int best = -1;
        for (final String end : new String[] { ". ", "? ", "! " }) {
            final int at = s.indexOf(end);
            if (at >= 0 && (best < 0 || at < best)) {
                best = at;
            }
        }
        return best < 0 ? 0 : best + 2;
    }
}
