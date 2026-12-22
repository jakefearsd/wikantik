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
package com.wikantik.api.pages;

import java.util.Map;

/**
 * Immutable configuration for a page save operation via {@link PageSaveHelper}.
 *
 * @param author              the author to record on the version; null leaves the author to the save pipeline
 * @param changeNote          the change note to record; null for none
 * @param markupSyntax        the markup syntax attribute, such as {@code markdown}; null for the default
 * @param expectedVersion     the version the caller last read; the save fails with a conflict if the page is at another
 *                            one. Zero or negative (the builder default is -1) means no version check
 * @param expectedContentHash the SHA-256 hash ({@link PageSaveHelper#computeContentHash}) of the full stored text the caller
 *                            last read; null means no hash check
 * @param metadata            frontmatter fields to write in front of the text; null leaves the text exactly as given
 *                            (an empty map is not null: it still triggers frontmatter handling)
 * @param replaceMetadata     with {@code metadata}: true writes only those fields, false merges them over the page's existing
 *                            frontmatter
 * @param expectAbsent        true to require that the page does not exist; takes precedence over the two expected-* checks
 */
public record SaveOptions(
        String author,
        String changeNote,
        String markupSyntax,
        int expectedVersion,
        String expectedContentHash,
        Map< String, Object > metadata,
        boolean replaceMetadata,
        boolean expectAbsent
) {
    public SaveOptions {
        // Preserve null — PageSaveHelper distinguishes "no metadata provided" (null)
        // from "empty metadata" (Map.of()) to decide whether to touch frontmatter.
        metadata = metadata == null ? null : Map.copyOf( metadata );
    }

    public static Builder builder() {
        return new Builder();
    }

    public static class Builder {
        private String author;
        private String changeNote;
        private String markupSyntax;
        private int expectedVersion = -1;
        private String expectedContentHash;
        private Map< String, Object > metadata;
        private boolean replaceMetadata;
        private boolean expectAbsent;

        public Builder author( final String a ) { this.author = a; return this; }
        public Builder changeNote( final String c ) { this.changeNote = c; return this; }
        public Builder markupSyntax( final String m ) { this.markupSyntax = m; return this; }
        public Builder expectedVersion( final int v ) { this.expectedVersion = v; return this; }
        public Builder expectedContentHash( final String h ) { this.expectedContentHash = h; return this; }
        public Builder metadata( final Map< String, Object > m ) {
            this.metadata = m == null ? null : Map.copyOf( m );
            return this;
        }
        public Builder replaceMetadata( final boolean r ) { this.replaceMetadata = r; return this; }

        /** The page must not exist: the save fails with a version conflict if it does (checked under the save lock). */
        public Builder expectAbsent( final boolean a ) { this.expectAbsent = a; return this; }

        public SaveOptions build() {
            return new SaveOptions( author, changeNote, markupSyntax, expectedVersion,
                    expectedContentHash, metadata, replaceMetadata, expectAbsent );
        }
    }
}
