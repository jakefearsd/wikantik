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
package com.wikantik;

import com.wikantik.api.engine.Initializable;
import com.wikantik.util.ClassUtil;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Map;

/**
 * Instantiates a class-mapped component, registers it in the engine's service registry and, if it is
 * {@link Initializable}, initializes it against the engine and its properties.
 *
 * <p>Extracted from {@link WikiEngine}. Invariant: components go straight into the registry, never through
 * {@code setManager}, because {@code setManager} rebuilds subsystem snapshots and a snapshot built from a half-filled
 * registry would poison the initializers that follow; the full snapshots are built by the subsystem factories after
 * every component is in. Stateless apart from the engine, so a test can build one over any engine. Logs under the
 * {@code WikiEngine} logger.</p>
 */
final class ComponentInstaller {

    private static final Logger LOG = LogManager.getLogger( WikiEngine.class );

    private final WikiEngine engine;

    ComponentInstaller( final WikiEngine engine ) {
        this.engine = engine;
    }

    /** Registers each extra class mapping (implementation class name to registry type name); a failure is logged and skipped. */
    void initExtraComponents( final Map< String, String > extraComponents ) {
        for( final Map.Entry< String, String > extraComponent : extraComponents.entrySet() ) {
            try {
                LOG.info( "Registering on WikiEngine {} as {}", extraComponent.getKey(), extraComponent.getValue() );
                initComponent( extraComponent.getKey(), Class.forName( extraComponent.getValue() ) );
            } catch( final Exception e ) {
                LOG.error( "Unable to start {}", extraComponent.getKey(), e );
            }
        }
    }

    < T > void initComponent( final Class< T > componentClass, final Object... initArgs ) throws Exception {
        initComponent( componentClass.getName(), componentClass, initArgs );
    }

    < T > void initComponent( final String componentInitClass, final Class< T > componentClass, final Object... initArgs ) throws Exception {
        final T component;
        if( initArgs == null || initArgs.length == 0 ) {
            component = ClassUtil.getMappedObject( componentInitClass );
        } else {
            component = ClassUtil.getMappedObject( componentInitClass, initArgs );
        }
        // Write directly to the service registry. Do NOT call setManager here — see the class Javadoc.
        engine.serviceRegistry().put( componentClass, component );
        if( Initializable.class.isAssignableFrom( component.getClass() ) ) {
            ( ( Initializable )component ).initialize( engine, engine.getWikiProperties() );
        }
    }
}
