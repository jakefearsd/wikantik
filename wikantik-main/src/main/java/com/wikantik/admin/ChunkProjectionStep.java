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
package com.wikantik.admin;

import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.frontmatter.ParsedPage;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.SystemPageRegistry;
import com.wikantik.auth.acl.AclDirectiveText;
import com.wikantik.knowledge.chunking.Chunk;
import com.wikantik.knowledge.chunking.ChunkDiff;
import com.wikantik.knowledge.chunking.ContentChunkRepository;
import com.wikantik.knowledge.chunking.ContentChunker;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

/**
 * The chunk-projection half of a {@link ContentIndexRebuildService} run: diff-applies each page's chunks
 * (unchanged chunks keep their ids and embeddings) and sweeps the chunks of pages that no longer exist.
 * Split out of the orchestrator so the state machine and the projection can be read separately. Counters
 * are the orchestrator's own (shared, not copied) and failures go to its error sink, so the rebuild
 * outcome accounting is unchanged.
 */
final class ChunkProjectionStep {

    private static final Logger LOG = LogManager.getLogger( ContentIndexRebuildService.class );

    private final PageManager pages;
    private final SystemPageRegistry systemPages;
    private final ContentChunkRepository chunkRepo;
    private final ContentChunker chunker;
    private final AtomicInteger pagesChunked;
    private final AtomicInteger chunksWritten;
    private final BiConsumer< String, Exception > errorSink;

    ChunkProjectionStep( final PageManager pages,
                         final SystemPageRegistry systemPages,
                         final ContentChunkRepository chunkRepo,
                         final ContentChunker chunker,
                         final AtomicInteger pagesChunked,
                         final AtomicInteger chunksWritten,
                         final BiConsumer< String, Exception > errorSink ) {
        this.pages = pages;
        this.systemPages = systemPages;
        this.chunkRepo = chunkRepo;
        this.chunker = chunker;
        this.pagesChunked = pagesChunked;
        this.chunksWritten = chunksWritten;
        this.errorSink = errorSink;
    }

    /** Diff-applies one page's chunks: unchanged chunks keep their ids and embeddings. */
    void rechunkPage( final Page page, final String name ) {
        try {
            final String content = pages.getPureText( page );
            // Full text stripped first, then parsed: see AclDirectiveText.parseStripped
            final ParsedPage parsed = AclDirectiveText.parseStripped( content );
            final List< Chunk > produced = chunker.chunk( name, parsed );
            final List< ChunkDiff.Stored > existing = chunkRepo.findByPage( name );
            final ChunkDiff.Diff diff = ChunkDiff.compute( existing, produced );
            chunkRepo.apply( name, diff );
            pagesChunked.incrementAndGet();
            chunksWritten.addAndGet( produced.size() );
        } catch ( final Exception | StackOverflowError e ) {
            // an Error too: one hostile page must be skipped, never end the whole rechunk or rebuild
            LOG.warn( "Chunker failed for page '{}': {}", name, e.toString(), e );
            errorSink.accept( name, e instanceof Exception ex ? ex : new IllegalStateException( e.toString(), e ) );
        }
    }

    /**
     * The listed pages plus any chunked page that exists now but was created or renamed after the rebuild
     * took its listing (the save-time projector already chunked it): those chunks must not be swept.
     */
    private Set< String > keepSetFor( final Set< String > chunkedPageNames ) {
        final Set< String > keep = new HashSet<>( chunkedPageNames );
        for ( final String name : chunkRepo.listDistinctPageNames() ) {
            if ( !keep.contains( name ) && !systemPages.isSystemPage( name ) && existsNow( name ) ) {
                keep.add( name );
            }
        }
        return keep;
    }

    private boolean existsNow( final String name ) {
        try {
            return pages.pageExists( name );
        } catch ( final ProviderException e ) {
            LOG.warn( "Could not check whether '{}' exists; keeping its chunks: {}", name, e.getMessage(), e );
            return true;
        }
    }

    /**
     * Removes the chunks of pages that no longer exist (and of system pages, which are never chunked).
     * Kept pages' chunks were diff-applied, so their ids -- and the embeddings that
     * cascade from them -- survive. An empty listing is a provider fault, not an empty wiki: sweeping
     * on it would cascade away every embedding.
     */
    void sweepRemovedPages( final Set< String > chunkedPageNames ) {
        try {
            if ( chunkedPageNames.isEmpty() ) {
                LOG.warn( "Rebuild listed no content pages; skipping the removed-page chunk sweep" );
            } else {
                final int swept = chunkRepo.deleteChunksOfPagesNotIn( keepSetFor( chunkedPageNames ) );
                LOG.info( "Rebuild swept {} chunk(s) of removed/system pages", swept );
            }
        } catch ( final RuntimeException e ) {
            LOG.warn( "Sweep of removed pages' chunks failed: {}", e.getMessage(), e );
            errorSink.accept( "<chunk-sweep>", e );
        }
    }
}
