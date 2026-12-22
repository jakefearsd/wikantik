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
package com.wikantik.connectors.filesystem;

import com.wikantik.connectors.ItemDigest;

import com.wikantik.api.connectors.*;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Full-scans a directory tree and emits one {@link SourceItem} per regular file, with the immediate parent
 * directory name as its single ACL ref. Configured only through properties, never from the admin UI,
 * because it reads host paths. It makes no network request, so {@code EgressGuard} does not apply.
 */
public final class FilesystemSourceConnector implements SourceConnector {

    private static final Logger LOG = LogManager.getLogger( FilesystemSourceConnector.class );

    private final String connectorId;
    private final Path root;

    public FilesystemSourceConnector( final String connectorId, final Path root ) {
        this.connectorId = connectorId;
        this.root = root;
    }

    @Override public String connectorId() { return connectorId; }

    @Override
    public SyncBatch poll( final SyncCursor cursor ) {
        final List< SourceItem > items = new ArrayList<>();
        boolean allRead = true;
        try ( Stream< Path > walk = Files.walk( root ) ) {
            for ( final Path p : ( Iterable< Path > ) walk.filter( Files::isRegularFile )::iterator ) {
                allRead &= add( items, p );
            }
        } catch ( final IOException | UncheckedIOException e ) {
            LOG.warn( "Filesystem connector '{}' scan of {} failed: {}", connectorId, root, e.getMessage() );
            // fail-closed: an empty complete batch — the orchestrator would then tombstone everything,
            // which is wrong on a scan error, so signal incomplete to skip tombstone derivation.
            return new SyncBatch( List.of(), List.of(), cursor, false );
        }
        if ( !allRead ) {
            // a file that exists but could not be read is not a file that was deleted: the batch is
            // incomplete so the orchestrator derives no tombstones (it would delete that file's page)
            LOG.warn( "Filesystem connector '{}': at least one file under {} was unreadable — batch marked "
                + "incomplete, no tombstones this cycle", connectorId, root );
            return new SyncBatch( items, List.of(), cursor, false );
        }
        return new SyncBatch( items, List.of(), new SyncCursor( scanWatermark() ), true );
    }

    /** @return {@code false} when the file could not be read and so was left out of {@code items} */
    private boolean add( final List< SourceItem > items, final Path file ) {
        try {
            final Path rel = root.relativize( file );
            final String relStr = rel.toString().replace( '\\', '/' );
            final byte[] content = Files.readAllBytes( file );
            final Map< String, Object > md = new LinkedHashMap<>();
            md.put( "path", relStr );
            md.put( "size", content.length );
            md.put( "modified", Files.getLastModifiedTime( file ).toString() );
            items.add( new SourceItem( "file:" + relStr, content, contentType( relStr ), md, parentDirAcl( rel, file ), ItemDigest.sha256Hex( content ) ) );
            return true;
        } catch ( final IOException e ) {
            LOG.warn( "Filesystem connector '{}' could not read {}: {}", connectorId, file, e.getMessage() );
            return false;
        }
    }

    /**
     * The single-segment ACL derived from the immediate parent directory name, or an
     * empty list when the item sits directly under {@code root} (no parent) or when the
     * parent path unexpectedly has no file-name component (an empty/root-like relative
     * path) — {@link Path#getFileName()} is nullable and must not be dereferenced blindly.
     */
    private List< String > parentDirAcl( final Path rel, final Path file ) {
        final Path parent = rel.getParent();
        if ( parent == null ) {
            return List.of();
        }
        final Path parentFileName = parent.getFileName();
        if ( parentFileName == null ) {
            LOG.warn( "Filesystem connector '{}': parent path of {} has no file-name component; skipping ACL", connectorId, file );
            return List.of();
        }
        return List.of( parentFileName.toString() );
    }

    private static String contentType( final String path ) {
        if ( path.endsWith( ".md" ) )   return "text/markdown";
        if ( path.endsWith( ".txt" ) )  return "text/plain";
        if ( path.endsWith( ".pdf" ) )  return "application/pdf";
        if ( path.endsWith( ".html" ) ) return "text/html";
        return "application/octet-stream";
    }

    private String scanWatermark() {
        // The cursor is the newest last-modified time (epoch millis) under root, so it is stable between
        // scans of an unchanged tree and moves forward when any file changes.
        try ( Stream< Path > walk = Files.walk( root ) ) {
            return walk.filter( Files::isRegularFile )
                .map( p -> { try { return Files.getLastModifiedTime( p ).toMillis(); } catch ( IOException e ) {
                    LOG.warn( "Could not read last-modified time of {}; counting it as 0: {}", p, e.getMessage() );
                    return 0L;
                } } )
                .max( Long::compareTo ).map( String::valueOf ).orElse( "0" );
        } catch ( final IOException | UncheckedIOException e ) {
            LOG.warn( "Could not walk {} to derive a cursor; using \"0\": {}", root, e.getMessage() );
            return "0";
        }
    }

}
