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

import java.io.File;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

/**
 * Resolves which file in the page directory holds a page: {@code .md} when it exists (it wins over
 * {@code .txt}), else {@code .txt}. The answer is cached per page name so the frequent
 * {@code findPage} calls skip the file-system probes. Split out of {@link AbstractFileProvider}.
 *
 * <p>Invariant: only an extension that was seen on disk is cached (a page that exists in neither form is
 * never cached, so a later create is found); a hit is returned without touching the disk, so callers
 * {@link #forget} a page whenever its file is deleted or renamed.
 */
final class PageFileExtensions {

    private final ConcurrentHashMap< String, String > cache = new ConcurrentHashMap<>();
    private final UnaryOperator< String > mangler;

    /** @param mangler turns a page name into its file-system name (the provider's overridable {@code mangleName}) */
    PageFileExtensions( final UnaryOperator< String > mangler ) {
        this.mangler = mangler;
    }

    /** The page's file; returned even if it does not exist (the {@code .txt} name then, for creation). */
    File find( final String pageDirectory, final String page ) {
        final String mangledName = mangler.apply( page );

        // Check cache first to avoid filesystem calls
        final String cachedExtension = cache.get( page );
        if( cachedExtension != null ) {
            return new File( pageDirectory, mangledName + cachedExtension );
        }

        // Cache miss - check filesystem and cache result
        final File mdFile = new File( pageDirectory, mangledName + AbstractFileProvider.MARKDOWN_EXT );
        if( mdFile.exists() ) {
            cache.put( page, AbstractFileProvider.MARKDOWN_EXT );
            return mdFile;
        }

        // Check if .txt file exists - only cache if it does
        final File txtFile = new File( pageDirectory, mangledName + AbstractFileProvider.FILE_EXT );
        if( txtFile.exists() ) {
            cache.put( page, AbstractFileProvider.FILE_EXT );
        }

        // Fall back to .txt extension (traditional wiki syntax)
        return txtFile;
    }

    /** The page's extension, {@code .md} when neither file exists (the default for new pages). */
    String extensionOf( final String pageDirectory, final String page ) {
        final String cachedExtension = cache.get( page );
        if( cachedExtension != null ) {
            return cachedExtension;
        }

        final String mangledName = mangler.apply( page );
        if( new File( pageDirectory, mangledName + AbstractFileProvider.MARKDOWN_EXT ).exists() ) {
            cache.put( page, AbstractFileProvider.MARKDOWN_EXT );
            return AbstractFileProvider.MARKDOWN_EXT;
        }

        if( new File( pageDirectory, mangledName + AbstractFileProvider.FILE_EXT ).exists() ) {
            cache.put( page, AbstractFileProvider.FILE_EXT );
            return AbstractFileProvider.FILE_EXT;
        }

        return AbstractFileProvider.MARKDOWN_EXT;
    }

    /** Records the extension a page was just written with. */
    void remember( final String page, final String extension ) {
        cache.put( page, extension );
    }

    /** Drops a page whose file was deleted, renamed or changed outside the provider. */
    void forget( final String page ) {
        cache.remove( page );
    }

    void clear() {
        cache.clear();
    }

    int size() {
        return cache.size();
    }
}
