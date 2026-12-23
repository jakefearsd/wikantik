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

import java.io.FileNotFoundException;
import java.net.URL;
import java.nio.file.Path;

/** The ways a setting may name a file: its path, {@code file:} and a path, or {@code classpath:}/{@code resource:} and a name. */
final class SsoFiles {

    private SsoFiles() {
    }

    /** The file inside the application that {@code location} names; null when it names one outside. */
    static URL packaged( final String location ) throws FileNotFoundException {
        for( final String prefix : new String[] { "classpath:", "resource:" } ) {
            if( location.startsWith( prefix ) ) {
                final String name = location.substring( prefix.length() ).replaceFirst( "^/+", "" );
                final URL found = SsoFiles.class.getClassLoader().getResource( name );
                if( found == null ) {
                    throw new FileNotFoundException( location );
                }
                return found;
            }
        }
        return null;
    }

    static Path path( final String location ) {
        return Path.of( location.startsWith( "file:" ) ? location.substring( "file:".length() ) : location );
    }
}
