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
package com.wikantik.providers;

import com.wikantik.api.core.Page;

import java.util.Properties;
import java.util.function.Supplier;

/**
 * Translates between a {@link Page}'s per-version metadata and the {@code <version>.<field>} keys of
 * {@code page.properties} that {@link VersioningFileProvider} keeps next to the archived versions.
 *
 * <p>The key names ({@code N.author}, {@code N.changenote}, {@code N.markup.syntax}) are the on-disk format:
 * they must not change. This class only reads and writes in-memory objects; all file I/O stays in the provider.
 */
final class VersionMetadata {

    private VersionMetadata() {
    }

    /**
     * Records author, change note and markup syntax of {@code page} as version {@code version} in {@code props},
     * and stamps the resolved author back onto the page.
     *
     * <p>The author is the page's own author, else {@code heritageAuthor} (the author carried over from a page
     * last maintained by FileSystemProvider, or {@code null}), else {@code "unknown"}. The change note and
     * markup syntax are written only when the page carries them.
     */
    static void record( final Page page, final Properties props, final int version, final String heritageAuthor ) {
        String newAuthor = page.getAuthor();
        if ( newAuthor == null ) {
            newAuthor = ( heritageAuthor != null ) ? heritageAuthor : "unknown";
        }
        page.setAuthor( newAuthor );
        props.setProperty( version + ".author", newAuthor );

        setIfPresent( props, version + ".changenote", page.getAttribute( Page.CHANGENOTE ) );
        setIfPresent( props, version + ".markup.syntax", page.getAttribute( Page.MARKUP_SYNTAX ) );
    }

    /**
     * Copies the recorded author, change note and markup syntax for {@code version} from {@code props} onto
     * {@code p}.
     *
     * @param heritageAuthor the author to use for a version with no {@code N.author} entry (a page last
     *                       maintained by FileSystemProvider), or {@code null}
     * @param defaultSyntax  supplies the markup syntax for a version that recorded none; consulted only then
     */
    static void apply( final Page p, final Properties props, final int version,
                       final String heritageAuthor, final Supplier<String> defaultSyntax ) {
        String author = props.getProperty( version + ".author" );
        if( author == null ) {
            author = heritageAuthor;
        }
        if( author != null ) {
            p.setAuthor( author );
        }

        final String changenote = props.getProperty( version + ".changenote" );
        if( changenote != null ) {
            p.setAttribute( Page.CHANGENOTE, changenote );
        }

        String markupSyntax = props.getProperty( version + ".markup.syntax" );
        if( markupSyntax == null ) {
            markupSyntax = defaultSyntax.get();
        }
        p.setAttribute( Page.MARKUP_SYNTAX, markupSyntax );
    }

    private static void setIfPresent( final Properties props, final String key, final String value ) {
        if( value != null ) {
            props.setProperty( key, value );
        }
    }
}
