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
package com.wikantik.pagegraph.references;

import com.wikantik.api.core.Page;
import com.wikantik.util.AtomicFileWriter;
import org.apache.commons.lang3.time.StopWatch;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The per-page attribute files under {@code refmgr-attr} in the engine's work directory: one file per page, named by
 * the MD5 of the page name, holding that page's serializable attributes. The format is private to this class and
 * stays the one the reference manager always wrote (version, timestamp, name, count, then key/object pairs), so old
 * and new code read each other's files.
 * <p>
 * Split out of {@link DefaultReferenceManager}; it holds no state beyond the work-directory lookup and does no
 * locking: the manager calls {@link #read}, {@link #write} and {@link #delete} under its monitor, as before.
 * Logs under the manager's logger name.
 */
final class PageAttributeStore {

    private static final Logger LOG = LogManager.getLogger( DefaultReferenceManager.class );
    private static final String SERIALIZATION_DIR  = "refmgr-attr";

    /** The file-format version: the same number that versions the reference snapshot. */
    private static final long FORMAT_VERSION = ReferenceSnapshotStore.FORMAT_VERSION;

    private final Supplier< String > workDir;

    /** @param workDir the engine's work directory, looked up on each use */
    PageAttributeStore( final Supplier< String > workDir ) {
        this.workDir = workDir;
    }

    /** The cache file name for {@code pageName} (MD5 hex plus {@code .cache}); null for a null name. */
    String hashFileName( final String pageName ) {
        if( pageName == null ) {
            return null;
        }
        try {
            final MessageDigest digest = MessageDigest.getInstance( "MD5" );
            final byte[] dig = digest.digest( pageName.getBytes( StandardCharsets.UTF_8 ) );

            return HexFormat.of().withUpperCase().formatHex( dig ) + ".cache";
        } catch( final NoSuchAlgorithmException e ) {
            LOG.fatal( "What do you mean - no such algorithm?", e );
            return null;
        }
    }

    private File fileFor( final String hashName ) {
        return new File( new File( workDir.get(), SERIALIZATION_DIR ), hashName );
    }

    /**
     *  Reads the serialized data from the disk back into {@code p}. Returns the date when the data was last written on
     *  disk, or 0 when there is no usable file.
     */
    long read( final Page p ) throws IOException, ClassNotFoundException {
        long saved = 0L;

        //  Find attribute cache, and check if it exists
        final String hashName = hashFileName( p.getName() );
        if( hashName != null ) {
            final File f = fileFor( hashName );
            if( !f.exists() ) {
                return 0L;
            }

            try( ObjectInputStream in = new ObjectInputStream( new BufferedInputStream( Files.newInputStream( f.toPath() ) ) ) ) {
                in.setObjectInputFilter( ReferenceSnapshotStore.SAFE_DESERIALIZE_FILTER );
                final StopWatch sw = new StopWatch();
                sw.start();
                LOG.debug( "Deserializing attributes for {}", p.getName() );

                final long ver = in.readLong();
                if( ver != FORMAT_VERSION ) {
                    LOG.debug( "File format has changed; cannot deserialize." );
                    return 0L;
                }

                saved = in.readLong();
                final String name  = in.readUTF();
                if( !name.equals( p.getName() ) ) {
                    LOG.debug( "File name does not match ({}), skipping...", name );
                    return 0L; // Not here
                }

                final long entries = in.readLong();
                for( int i = 0; i < entries; i++ ) {
                    final String key   = in.readUTF();
                    final Object value = in.readObject();
                    p.setAttribute( key, value );
                    LOG.debug( "   attr: {}={}", key, value );
                }

                sw.stop();
                LOG.debug( "Read serialized data for {} successfully in {}", name, sw );
                p.setHasMetadata();
            }
        }

        return saved;
    }

    /**
     *  Writes the page's attributes to its attribute file.  The format is private, don't touch it. A page with no
     *  attributes has its file removed instead.
     */
    void write( final Page p ) {
        final StopWatch sw = new StopWatch();
        sw.start();

        final String hashName = hashFileName( p.getName() );
        if( hashName != null ) {
            final File dir = new File( workDir.get(), SERIALIZATION_DIR );
            if( !dir.exists() && !dir.mkdirs() ) {
                LOG.warn( "Failed to create reference serialization directory: {}", dir.getAbsolutePath() );
            }

            //  Create a digest for the name
            final File f = new File( dir, hashName );

            try {
                // snapshot the attributes map to avoid ConcurrentModificationException
                final Map< String, Object > attrSnapshot = new LinkedHashMap<>( p.getAttributes() );
                final Set< Map.Entry < String, Object > > entries = attrSnapshot.entrySet();

                if(entries.isEmpty()) {
                    //  Nothing to serialize, therefore we will just simply remove the serialization file so that the
                    //  next time we boot, we don't deserialize old data.
                    if( f.exists() && !f.delete() ) {
                        LOG.warn( "Failed to delete stale reference serialization file: {}", f.getAbsolutePath() );
                    }
                    return;
                }

                AtomicFileWriter.write( f.toPath(), raw -> {
                    try( ObjectOutputStream out = new ObjectOutputStream( raw ) ) {
                        out.writeLong( FORMAT_VERSION );
                        out.writeLong( System.currentTimeMillis() ); // Timestamp
                        out.writeUTF( p.getName() );
                        out.writeLong( entries.size() );

                        for( final Map.Entry< String, Object > e : entries ) {
                            if( e.getValue() instanceof Serializable serializableValue ) {
                                out.writeUTF( e.getKey() );
                                out.writeObject( serializableValue );
                            }
                        }
                    }
                } );

            } catch( final IOException e ) {
                // LOG.error justified: the attribute cache could not be written; the next boot re-reads the page instead
                LOG.error( "Unable to serialize!", e );
            } finally {
                sw.stop();
                LOG.debug( "serialization for {} done - took {}", p.getName(), sw );
            }
        }
    }

    /** Removes the attribute file of {@code pageName}, if any. */
    void delete( final String pageName ) {
        final String hashName = hashFileName( pageName );
        if( hashName != null ) {
            final File f = fileFor( hashFileName( pageName ) );
            if( f.exists() && !f.delete() ) {
                LOG.warn( "Failed to delete reference serialization file: {}", f.getAbsolutePath() );
            }
        }
    }
}
