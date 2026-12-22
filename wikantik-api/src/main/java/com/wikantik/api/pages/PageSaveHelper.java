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

import com.wikantik.api.managers.PageManager;

import com.wikantik.api.core.Context;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.api.spi.Wiki;
import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.api.frontmatter.FrontmatterWriter;
import com.wikantik.api.frontmatter.ParsedPage;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Centralizes the page save workflow: optimistic locking, metadata merging,
 * frontmatter serialization, and page attribute setup.
 */
public class PageSaveHelper {

    private final Engine engine;
    private final PageManager pageManager;

    @SuppressFBWarnings( value = "EI_EXPOSE_REP2",
            justification = "Engine is the shared runtime singleton; the helper is intentionally bound to it, not a private copy." )
    public PageSaveHelper( final Engine engine, final PageManager pageManager ) {
        this.engine = engine;
        this.pageManager = pageManager;
    }

    /**
     * Saves page text with the given options.  Performs optimistic locking checks,
     * optional metadata/frontmatter handling, and sets page attributes before delegating
     * to {@link PageManager#saveText(Context, String)}.
     *
     * @param pageName the wiki page name
     * @param text     the page body (without frontmatter when metadata is provided separately)
     * @param options  save configuration
     * @return the saved Page
     * @throws VersionConflictException if optimistic locking fails
     * @throws WikiException            on any other save failure
     */
    public Page saveText( final String pageName, final String text, final SaveOptions options ) throws WikiException {
        return saveTracked( pageName, text, options ).page();
    }

    /**
     * As {@link #saveText}, but reports the version this call wrote (not whatever is latest by the time it returns), and
     * evaluates the optimistic-locking checks atomically with the write.
     *
     * @return what the save wrote; {@link SaveOutcome#unchanged()} is true when the text was identical to the stored text
     * @throws VersionConflictException if an optimistic-locking check of {@code options} fails
     * @throws SavedButPostSaveFailedException when the page was written but the post-save handling failed
     */
    public SaveOutcome saveTracked( final String pageName, final String text, final SaveOptions options )
            throws WikiException {
        return saveTracked( pageName, text, options, SaveGuard.NONE );
    }

    /**
     * As {@link #saveTracked(String, String, SaveOptions)}, with a further precondition the caller adds to the options'
     * checks; it is evaluated after them, under the page's save lock, atomically with the write.
     *
     * @throws SavedButPostSaveFailedException when the page was written but the post-save handling failed
     */
    public SaveOutcome saveTracked( final String pageName, final String text, final SaveOptions options,
                                    final SaveGuard extra ) throws WikiException {
        final PageManager pm = pageManager;
        final String effectiveText = buildEffectiveText( pm, pageName, text, options );

        // Create page, set attributes, create context, save
        final Page page = Wiki.contents().page( engine, pageName );
        applyAttributes( page, options );
        final Context context = Wiki.context().create( engine, page );
        final SaveGuard optionsGuard = guardFor( pageName, options );
        final SaveGuard guard = extra == SaveGuard.NONE ? optionsGuard : ( current, currentText ) -> {
            optionsGuard.check( current, currentText );
            extra.check( current, currentText );
        };
        return pm.saveText( context, effectiveText, guard );
    }

    /** The version and content-hash optimistic-locking checks as a guard, evaluated under the page's save lock. */
    private static SaveGuard guardFor( final String pageName, final SaveOptions options ) {
        if( options.expectAbsent() ) {
            return ( current, currentText ) -> {
                if( current != null ) {
                    throw new VersionConflictException( pageName, Math.max( current.getVersion(), 1 ), 0, false );
                }
            };
        }
        if( options.expectedVersion() <= 0 && options.expectedContentHash() == null ) {
            return SaveGuard.NONE;
        }
        return ( current, currentText ) -> {
            if( options.expectedVersion() > 0 && current != null
                    && Math.max( current.getVersion(), 1 ) != options.expectedVersion() ) {
                throw new VersionConflictException( pageName, Math.max( current.getVersion(), 1 ),
                        options.expectedVersion(), false );
            }
            if( options.expectedContentHash() != null ) {
                final String currentHash = computeContentHash( currentText != null ? currentText : "" );
                if( !currentHash.equals( options.expectedContentHash() ) ) {
                    throw new VersionConflictException( pageName, -1, -1, true );
                }
            }
        };
    }

    /** Builds the page text to persist, merging/writing frontmatter when metadata is supplied. */
    private String buildEffectiveText( final PageManager pm, final String pageName, final String text,
                                        final SaveOptions options ) {
        if( options.metadata() == null ) {
            return text;
        }
        final Map< String, Object > effectiveMetadata = options.replaceMetadata()
                ? options.metadata()
                : mergeMetadata( pm, pageName, options.metadata() );
        return FrontmatterWriter.write( effectiveMetadata, text );
    }

    /** Applies the optional author/markup-syntax/change-note attributes onto the new page. */
    private static void applyAttributes( final Page page, final SaveOptions options ) {
        if( options.author() != null ) {
            page.setAuthor( options.author() );
        }
        if( options.markupSyntax() != null ) {
            page.setAttribute( Page.MARKUP_SYNTAX, options.markupSyntax() );
        }
        if( options.changeNote() != null ) {
            page.setAttribute( Page.CHANGENOTE, options.changeNote() );
        }
    }

    /**
     * Merges caller-supplied metadata with existing page frontmatter.
     * Caller fields take precedence over existing fields; existing fields the caller does not name are kept.
     *
     * @param pageManager    the page manager to read the latest stored text from
     * @param pageName       the page whose frontmatter is merged
     * @param callerMetadata the new fields
     * @return {@code callerMetadata} itself when the page has no text or no frontmatter, else a new ordered map: the
     *         existing fields followed by the caller's
     */
    public Map< String, Object > mergeMetadata( final PageManager pageManager,
                                                  final String pageName,
                                                  final Map< String, Object > callerMetadata ) {
        final String existingText = pageManager.getPureText( pageName, PageProvider.LATEST_VERSION );
        if( existingText == null || existingText.isEmpty() ) {
            return callerMetadata;
        }

        final ParsedPage parsed = FrontmatterParser.parse( existingText );
        if( parsed.metadata().isEmpty() ) {
            return callerMetadata;
        }

        final Map< String, Object > merged = new LinkedHashMap<>( parsed.metadata() );
        merged.putAll( callerMetadata );
        return merged;
    }

    /**
     * Computes a SHA-256 hex digest of the given content string.
     *
     * @param content the text to hash; hashed as UTF-8, so the digest is the one {@link SaveOptions#expectedContentHash()} compares against
     * @return the digest as lower-case hex
     */
    public static String computeContentHash( final String content ) {
        try {
            final MessageDigest digest = MessageDigest.getInstance( "SHA-256" );
            final byte[] hash = digest.digest( content.getBytes( StandardCharsets.UTF_8 ) );
            return HexFormat.of().formatHex( hash );
        } catch( final NoSuchAlgorithmException e ) {
            throw new RuntimeException( "SHA-256 not available", e );
        }
    }
}
