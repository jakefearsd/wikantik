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
package com.wikantik.auth.sso;

import com.wikantik.util.CredentialAddress;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.time.Duration;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * A document that an identity provider publishes about itself: OpenID Connect discovery or SAML metadata. It is read at
 * the first sign-in, never at startup, so a provider that is down holds nothing up. Until it has been read once, every
 * sign-in may try again, but not within two seconds of the last try. After that the wiki asks once a minute at most, and
 * only while people sign in, whether it has changed; a change that cannot be read leaves the last good one in use. One that
 * says when it ends is not used after that, and is then read anew as if it had never been read.
 *
 * @param <T> what the document is read into
 */
final class ProviderDocument< T > {

    private static final Logger LOG = LogManager.getLogger( ProviderDocument.class );

    private static final long RETRY = Duration.ofSeconds( 2 ).toNanos();
    private static final long RECHECK = Duration.ofMinutes( 1 ).toNanos();

    /** Reads the document; whatever it throws means that this version cannot be used. */
    @FunctionalInterface
    interface Reader< T > {
        T read( InputStream in ) throws Exception;
    }

    private final String location;
    private final int connectMillis;
    private final int readMillis;
    private final Reader< T > reader;
    private final Predicate< T > inTime;
    private final LongSupplier nanoClock;
    private final ReentrantLock asking = new ReentrantLock();
    private volatile T loaded;
    private Long checkedAt;
    private long modified;

    /** A document without an end. */
    ProviderDocument( final String location, final int connectMillis, final int readMillis, final Reader< T > reader ) {
        this( location, connectMillis, readMillis, reader, document -> true, System::nanoTime );
    }

    /**
     * @param location an http(s) address, {@code classpath:}, {@code resource:} or {@code file:} followed by a path, or a file's path
     * @param inTime   false once the document may no longer be used
     */
    ProviderDocument( final String location, final int connectMillis, final int readMillis, final Reader< T > reader,
                      final Predicate< T > inTime ) {
        this( location, connectMillis, readMillis, reader, inTime, System::nanoTime );
    }

    ProviderDocument( final String location, final int connectMillis, final int readMillis, final Reader< T > reader,
                      final Predicate< T > inTime, final LongSupplier nanoClock ) {
        this.location = location;
        this.connectMillis = connectMillis;
        this.readMillis = readMillis;
        this.reader = reader;
        this.inTime = inTime;
        this.nanoClock = nanoClock;
    }

    /**
     * True for an address whose answer could be changed on the way (SA-131): the document says where the client secret goes
     * and with which keys a sign-in is checked. A file is no such address.
     */
    static boolean isInTheOpen( final String location ) {
        return isAddress( location.trim() ) && !CredentialAddress.isAllowed( location );
    }

    private static boolean isAddress( final String location ) {
        return location.startsWith( "http" );
    }

    /**
     * The document as last read.
     *
     * @throws IllegalStateException when there is none that may be used, and none can be read now
     */
    T get() {
        if( isUsable( loaded ) ) {
            if( asking.tryLock() ) { // the others go on with what is known
                try {
                    recheck();
                } finally {
                    asking.unlock();
                }
            }
            final T known = loaded;
            if( isUsable( known ) ) { // it may have ended meanwhile
                return known;
            }
        }
        asking.lock();
        try {
            if( !isUsable( loaded ) ) {
                if( !due( RETRY ) ) {
                    throw new IllegalStateException( "The identity provider's document " + location + " could not be read a moment ago" );
                }
                try {
                    read();
                } catch( final Exception e ) {
                    throw new IllegalStateException( "The identity provider's document " + location + " cannot be read", e );
                }
            }
            return loaded;
        } finally {
            asking.unlock();
        }
    }

    private boolean isUsable( final T document ) {
        return document != null && inTime.test( document );
    }

    private void recheck() {
        if( !due( RECHECK ) ) {
            return;
        }
        try {
            final URLConnection connection = connect();
            if( connection instanceof HttpURLConnection http ) {
                http.setRequestMethod( "HEAD" );
            }
            final long now = connection.getLastModified();
            close( connection );
            if( now != modified ) {
                read();
                LOG.info( "The identity provider's document {} has changed and was read again", location );
            }
        } catch( final Exception e ) {
            LOG.warn( "The identity provider's document {} cannot be read again; the last one stays in use: {}", location, e.toString() );
        }
    }

    /** True when the last look at the document was long enough ago; the caller looks now. */
    private boolean due( final long pause ) {
        final long now = nanoClock.getAsLong();
        if( checkedAt != null && now - checkedAt < pause ) {
            return false;
        }
        checkedAt = now;
        return true;
    }

    private void read() throws Exception {
        final URLConnection connection = connect();
        try( InputStream in = connection.getInputStream() ) {
            final long version = connection.getLastModified();
            final T found = reader.read( in );
            if( !inTime.test( found ) ) {
                throw new IllegalArgumentException( "it has reached the end it names" );
            }
            loaded = found;
            modified = version;
        }
    }

    private URLConnection connect() throws IOException {
        final URLConnection connection = url().openConnection();
        connection.setConnectTimeout( connectMillis );
        connection.setReadTimeout( readMillis );
        connection.setUseCaches( false );
        return connection;
    }

    /** A connection to a file is open as soon as its date was asked for. */
    private static void close( final URLConnection connection ) throws IOException {
        if( connection instanceof HttpURLConnection http ) {
            http.disconnect();
        } else {
            connection.getInputStream().close();
        }
    }

    private URL url() throws IOException {
        if( isAddress( location ) ) {
            return URI.create( location ).toURL();
        }
        final URL packaged = SsoFiles.packaged( location );
        return packaged != null ? packaged : SsoFiles.path( location ).toUri().toURL();
    }
}
