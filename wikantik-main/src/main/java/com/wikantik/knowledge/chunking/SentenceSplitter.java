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

import com.wikantik.util.TokenEstimator;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits an oversized paragraph into chunks no larger than a token budget: first on sentence boundaries,
 * then (for a single over-long sentence) on whitespace. Pure; the chunk boundaries it yields feed chunk hashes.
 */
final class SentenceSplitter {
    private static final Logger LOG = LogManager.getLogger( ContentChunker.class );

    private SentenceSplitter() {
    }

    static List<String> split(String text, int maxTokens) {
        List<String> chunks = new ArrayList<>();
        String[] sentences = text.split("(?<=[.!?])\\s+(?=[A-Z]|\\n)");
        StringBuilder cur = new StringBuilder();
        for (String s : sentences) {
            if (TokenEstimator.estimate(cur.toString()) + TokenEstimator.estimate(s) > maxTokens
                && cur.length() > 0) {
                chunks.add(cur.toString());
                cur.setLength(0);
            }
            if (TokenEstimator.estimate(s) > maxTokens) {
                for (String token : s.split("\\s+")) {
                    if (TokenEstimator.estimate(cur.toString()) + TokenEstimator.estimate(token) > maxTokens
                        && cur.length() > 0) {
                        chunks.add(cur.toString());
                        cur.setLength(0);
                        LOG.debug("Single sentence exceeded max tokens ({}); falling back to whitespace split", maxTokens);
                    }
                    cur.append(token).append(' ');
                }
            } else {
                cur.append(s).append(' ');
            }
        }
        if (cur.length() > 0) {
            chunks.add(cur.toString());
        }
        return chunks;
    }
}
