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
package com.wikantik.render;

import com.wikantik.api.core.Context;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.parser.WikiDocument;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.lang.reflect.Constructor;
import java.util.Map;

/**
 * Resolves and instantiates the configured {@link WikiRenderer} implementations for {@link DefaultRenderingManager}
 * (GoF Strategy: one registered constructor per rendering mode). Stateless: the mode map stays owned by the manager.
 * Failures are logged under the manager's logger name, as before the split.
 */
final class RendererStrategies {

    private static final Logger LOG = LogManager.getLogger( DefaultRenderingManager.class );

    private RendererStrategies() {
    }

    /** The {@code (Context, WikiDocument)} constructor of {@code renderImplName}; a {@link WikiException} when it cannot be found. */
    static Constructor< ? > resolve( final String renderImplName, final Class< ? >[] rendererParams ) throws WikiException {
        Constructor< ? > c = null;
        try {
            final Class< ? > clazz = Class.forName( renderImplName );
            c = clazz.getConstructor( rendererParams );
        } catch( final ClassNotFoundException e ) {
            // LOG.error justified: a missing renderer class is a configuration failure that stops the wiki starting
            LOG.error( "Unable to find WikiRenderer implementation {}", renderImplName );
        } catch( final SecurityException e ) {
            // LOG.error justified: as above
            LOG.error( "Unable to access the WikiRenderer(WikiContext,WikiDocument) constructor for {}", renderImplName );
        } catch( final NoSuchMethodException e ) {
            // LOG.error justified: as above
            LOG.error( "Unable to locate the WikiRenderer(WikiContext,WikiDocument) constructor for {}", renderImplName );
        }
        if( c == null ) {
            throw new WikiException( "Failed to get WikiRenderer '" + renderImplName + "'." );
        }
        return c;
    }

    /** A new renderer for {@code mode} from {@code strategies}, or null when the mode is unregistered or instantiation fails. */
    @SuppressWarnings( "unchecked" )
    static < T extends WikiRenderer > T create( final Map< String, Constructor< ? > > strategies, final String mode,
                                                final Context context, final WikiDocument doc ) {
        final Constructor< ? > ctor = strategies.get( mode );
        if ( ctor == null ) {
            // LOG.error justified: a mode with no renderer yields no output for the request
            LOG.error( "No renderer registered for mode: {}", mode );
            return null;
        }
        try {
            return ( T ) ctor.newInstance( context, doc );
        } catch( final Exception e ) {
            // LOG.error justified: the renderer could not be built, so the request renders nothing
            LOG.error( "Unable to create WikiRenderer for mode {}", mode, e );
        }
        return null;
    }
}
