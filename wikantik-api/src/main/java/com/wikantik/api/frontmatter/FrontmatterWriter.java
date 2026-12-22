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
package com.wikantik.api.frontmatter;

import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

import java.util.Map;

/**
 * Serializes YAML frontmatter and body text back into a wiki page string.
 */
public final class FrontmatterWriter {

    private FrontmatterWriter() {
    }

    /**
     * Combines metadata and body into a page text string with YAML frontmatter. The block uses LF line endings, block
     * style, the iteration order of {@code metadata}, and SnakeYAML's default folding of long scalars.
     *
     * @param metadata the frontmatter fields (null or empty means no frontmatter block)
     * @param body     the page body text (may be null)
     * @return the combined page text
     */
    public static String write( final Map< String, Object > metadata, final String body ) {
        return write( metadata, body, true );
    }

    /**
     * {@link #write} that never folds a long scalar across lines: for a text that is scanned rather than stored (the
     * access rules a deleted page's frontmatter held, MultiEdit ruling F1), where a folded {@code [{ALLOW …}]} would no
     * longer read as one rule.
     *
     * @param metadata the frontmatter fields (null or empty means no frontmatter block)
     * @param body     the page body text (may be null)
     * @return the combined page text, each scalar on one line
     */
    public static String writeUnfolded( final Map< String, Object > metadata, final String body ) {
        return write( metadata, body, false );
    }

    private static String write( final Map< String, Object > metadata, final String body, final boolean fold ) {
        final String safeBody = body == null ? "" : body;

        if ( metadata == null || metadata.isEmpty() ) {
            return safeBody;
        }

        final DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle( DumperOptions.FlowStyle.BLOCK );
        options.setPrettyFlow( true );
        if ( !fold ) {
            options.setSplitLines( false );
            options.setWidth( Integer.MAX_VALUE );
        }

        final Yaml yaml = new Yaml( options );
        final String yamlStr = yaml.dump( metadata );

        final StringBuilder sb = new StringBuilder();
        sb.append( "---\n" );
        sb.append( yamlStr );
        // SnakeYAML's dump always ends with \n, so we just append the closing delimiter
        sb.append( "---\n" );
        sb.append( safeBody );

        return sb.toString();
    }

    /**
     * {@link #write} for a rewrite of {@code original}: the frontmatter block takes the original's line endings (CRLF when it
     * has any), so a save-time filter that rewrites CRLF text (the save path normalises page text to CRLF) does not store
     * mixed line endings — which would make the next unedited save differ and create a new version. The body is kept as is.
     *
     * @param original the text being rewritten (null is treated as LF)
     * @param metadata the frontmatter fields (null or empty means no frontmatter block)
     * @param body     the page body text (may be null)
     * @return the combined page text
     */
    public static String writeLike( final String original, final Map< String, Object > metadata, final String body ) {
        final String safeBody = body == null ? "" : body;
        final String frontmatter = write( metadata, "" );
        if ( original == null || !original.contains( "\r\n" ) ) {
            return frontmatter + safeBody;
        }
        return frontmatter.replace( "\n", "\r\n" ) + safeBody;
    }
}
