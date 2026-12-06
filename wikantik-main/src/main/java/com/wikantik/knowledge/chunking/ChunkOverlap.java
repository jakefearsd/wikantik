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
 * feeds chunk hashes, so the arithmetic (4 chars per token, tail of the ORIGINAL previous text) is fixed.
 */
final class ChunkOverlap {

    private ChunkOverlap() {
    }

    /**
     * Prepends the tail of each chunk to the next chunk under the SAME heading_path, so a
     * fact that straddles a chunk boundary appears whole in at least one chunk. Each chunk's
     * tail is taken from the ORIGINAL (un-overlapped) text, so overlap does not compound.
     * Off when {@code overlapTokens <= 0}. The 2026-06-14 probe showed a small @5/@20 gain.
     */
    static List<Chunk> apply(List<Chunk> chunks, int overlapTokens) {
        final int overlapChars = overlapTokens * 4;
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
            final String pt = prev.text();
            final String tail = pt.length() <= overlapChars ? pt : pt.substring(pt.length() - overlapChars);
            out.add(ChunkFactory.build(cur.pageName(), cur.chunkIndex(), cur.headingPath(),
                               tail + "\n\n" + cur.text()));
        }
        return out;
    }
}
