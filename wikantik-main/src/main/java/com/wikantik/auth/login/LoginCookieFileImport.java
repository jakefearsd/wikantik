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
package com.wikantik.auth.login;

import com.wikantik.util.FileUtil;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;

/**
 * One-time import of the old file-based remember-me records ({@code <workDir>/logincookies}: file name is the
 * token, content is the login name, expiry is the file's mtime plus the expiry days) into {@code login_token}.
 * A file is deleted only after its record is stored or found expired, so a failed start loses nothing.
 */
final class LoginCookieFileImport {

    private static final Logger LOG = LogManager.getLogger( LoginCookieFileImport.class );

    private LoginCookieFileImport() { }

    /** Imports every readable file in {@code dir}; returns the number of records inserted. */
    static int run( final LoginTokenStore store, final File dir, final int expiryDays, final Instant now ) {
        if( !dir.isDirectory() ) {
            return 0;
        }
        final File[] files = dir.listFiles();
        if( files == null ) {
            LOG.warn( "Could not list the remember-me cookie directory {}; skipping the import", dir.getAbsolutePath() );
            return 0;
        }
        int inserted = 0;
        for( final File file : files ) {
            final String owner = ownerOrNull( file, dir );
            if( owner == null ) {
                continue;
            }
            final Instant expires = Instant.ofEpochMilli( file.lastModified() ).plus( Duration.ofDays( expiryDays ) );
            if( expires.isAfter( now ) ) {
                try {
                    if( store.insertIfAbsent( file.getName(), owner, LoginTokenStore.Origin.PASSWORD, expires ) ) {
                        inserted++;
                    }
                } catch( final SQLException e ) {
                    // The file name is the bearer token: report only the directory.
                    LOG.warn( "Could not import a remember-me cookie file from {}; leaving the rest for the next start: {}",
                            dir.getAbsolutePath(), e.getMessage(), e );
                    return inserted;
                }
            }
            if( !file.delete() ) {
                LOG.warn( "Could not delete an imported remember-me cookie file in {}", dir.getAbsolutePath() );
            }
        }
        final String[] left = dir.list();
        if( left != null && left.length == 0 && !dir.delete() ) {
            LOG.warn( "Could not remove the empty remember-me cookie directory {}", dir.getAbsolutePath() );
        }
        if( inserted > 0 ) {
            LOG.info( "Imported {} remember-me cookie file(s) into the database", inserted );
        }
        return inserted;
    }

    /** The login in the file, or null (with a WARN) when it is not a readable non-empty regular file. */
    private static String ownerOrNull( final File file, final File dir ) {
        if( !file.isFile() ) {
            LOG.warn( "Skipping {} in the remember-me cookie directory {}: not a regular file", "a non-file entry", dir.getAbsolutePath() );
            return null;
        }
        try( Reader in = new BufferedReader( new InputStreamReader( Files.newInputStream( file.toPath() ), StandardCharsets.UTF_8 ) ) ) {
            final String owner = FileUtil.readContents( in ).trim();
            if( owner.isEmpty() ) {
                LOG.warn( "Skipping an empty remember-me cookie file in {}", dir.getAbsolutePath() );
                return null;
            }
            return owner;
        } catch( final IOException e ) {
            LOG.warn( "Could not read a remember-me cookie file in {}; skipping it: {}", dir.getAbsolutePath(), e.getMessage() );
            return null;
        }
    }
}
