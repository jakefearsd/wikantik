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

import com.wikantik.api.Release;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.util.PropertyReader;
import jakarta.servlet.ServletContext;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Properties;

/**
 * The one-engine-per-web-application lookup behind {@code WikiEngine.getInstance(...)}: the engine is cached as a
 * {@link ServletContext} attribute and built (and started) on the first request for it.
 *
 * <p>Extracted from {@link WikiEngine} so the engine class stays a facade. Invariant: it is only called from the
 * {@code static synchronized} {@code getInstance} overloads, so the check-then-create below runs under the
 * {@code WikiEngine} class lock. Logs under the {@code WikiEngine} logger, as before the move.</p>
 */
final class WikiEngineInstances {

    /** The ServletContext attribute an engine is cached under. */
    static final String ATTR_WIKIENGINE = "com.wikantik.WikiEngine";

    private static final Logger LOG = LogManager.getLogger( WikiEngine.class );

    private WikiEngineInstances() {
    }

    /**
     *  Returns the engine cached on {@code context}, building and starting one on the first call.
     *
     *  @param context The ServletContext of the webapp servlet/JSP calling this method.
     *  @param props  A set of properties, or null, to load the webapp's default wikantik.properties.
     *  @return One fully functional, properly behaving WikiEngine.
     *  @throws InternalWikiException If the WikiEngine instantiation fails.
     */
    static WikiEngine getOrCreate( final ServletContext context, final Properties props ) throws InternalWikiException {
        WikiEngine engine = ( WikiEngine )context.getAttribute( ATTR_WIKIENGINE );
        if( engine == null ) {
            final String appid = Integer.toString( context.hashCode() );
            context.log( " Assigning new engine to " + appid );
            try {
                final Properties effective = props == null ? PropertyReader.loadWebAppProps( context ) : props;

                engine = new WikiEngine( context, appid );
                try {
                    //  Note: May be null, if JSPWiki has been deployed in a WAR file.
                    engine.start( effective );
                    LOG.info( "Root path for this Wiki is: '{}'", engine.getRootPath() );
                } catch( final Exception e ) {
                    final String msg = Release.APPNAME + ": Unable to load and setup properties from wikantik.properties. " + e.getMessage();
                    context.log( msg );
                    LOG.error( msg, e );
                    throw new WikiException( msg, e );
                }
                context.setAttribute( ATTR_WIKIENGINE, engine );
            } catch( final Exception e ) {
                context.log( "ERROR: Failed to create a Wiki engine: " + e.getMessage() );
                LOG.error( "ERROR: Failed to create a Wiki engine, stacktrace follows ", e );
                throw new InternalWikiException( "No wiki engine, check logs.", e );
            }
        }
        return engine;
    }
}
