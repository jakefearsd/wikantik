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
package com.wikantik.util;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Properties;
import java.util.Set;

/**
 * Reads every properties file of one name that the class path holds, layered: the operator's file over the defaults
 * bundled in a jar. Asking a class loader for the single resource returns only the first of them, so on a flat class
 * path the bundled defaults would be lost as soon as an operator's file exists.
 */
public final class LayeredProperties {

    private static final Logger LOG = LogManager.getLogger( LayeredProperties.class );

    private LayeredProperties() {
    }

    /**
     * Within one loader an earlier class path entry wins; a later loader in {@code loaders} wins over an earlier one.
     *
     * @param resourceName the file's name, without a leading slash
     * @param loaders      the loaders to read, weakest first; {@code null} and a loader already read are skipped
     * @return the merged settings; empty when no file exists. A file that cannot be read is logged and skipped.
     */
    public static Properties load( final String resourceName, final ClassLoader... loaders ) {
        final Properties merged = new Properties();
        final Set< ClassLoader > seen = Collections.newSetFromMap( new IdentityHashMap<>() );
        for ( final ClassLoader loader : loaders ) {
            if ( loader != null && seen.add( loader ) ) {
                for ( final URL file : find( resourceName, loader ).reversed() ) {
                    merged.putAll( read( file ) );
                }
            }
        }
        return merged;
    }

    private static List< URL > find( final String resourceName, final ClassLoader loader ) {
        try {
            return Collections.list( loader.getResources( resourceName ) );
        } catch ( final IOException e ) {
            LOG.warn( "Could not look for {}: {}", resourceName, e.getMessage() );
            return List.of();
        }
    }

    private static Properties read( final URL file ) {
        final Properties p = new Properties();
        try ( InputStream in = file.openStream() ) {
            p.load( in );
        } catch ( final IOException | IllegalArgumentException e ) { // the latter: a malformed unicode escape
            LOG.warn( "Could not read settings file {}: {}", file, e.getMessage() );
        }
        return p;
    }
}
