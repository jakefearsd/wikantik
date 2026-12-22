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
package com.wikantik.api.spi;

import com.wikantik.util.PropertyReader;
import com.wikantik.util.TextUtil;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import jakarta.servlet.ServletContext;
import java.nio.file.ProviderNotFoundException;
import java.util.Properties;
import java.util.ServiceLoader;

/**
 * Entry point to the pluggable implementations behind the {@code com.wikantik.api.spi} interfaces. Each is chosen by
 * class name, from the property {@code wikantik.provider.impl.<name>} (default: the implementation in
 * {@code com.wikantik.spi}), and must be registered with {@link ServiceLoader}.
 * <p>
 * The defaults are loaded when this class is initialised; {@link #init(ServletContext)} reloads them from the web
 * application's properties at startup. The fields are volatile so that a reload is seen by every thread, but the
 * reload is not atomic: do not call {@link #init(ServletContext)} while requests are being served.
 */
public class Wiki {

    private static final String PROP_PROVIDER_IMPL_ACLS = "wikantik.provider.impl.acls";
    private static final String PROP_PROVIDER_IMPL_CONTENTS = "wikantik.provider.impl.contents";
    private static final String PROP_PROVIDER_IMPL_CONTEXT = "wikantik.provider.impl.context";
    private static final String PROP_PROVIDER_IMPL_ENGINE = "wikantik.provider.impl.engine";
    private static final String PROP_PROVIDER_IMPL_SESSION = "wikantik.provider.impl.session";
    private static final String DEFAULT_PROVIDER_IMPL_ACLS = "com.wikantik.spi.AclsSPIDefaultImpl";
    private static final String DEFAULT_PROVIDER_IMPL_CONTENTS = "com.wikantik.spi.ContentsSPIDefaultImpl";
    private static final String DEFAULT_PROVIDER_IMPL_CONTEXT = "com.wikantik.spi.ContextSPIDefaultImpl";
    private static final String DEFAULT_PROVIDER_IMPL_ENGINE = "com.wikantik.spi.EngineSPIDefaultImpl";
    private static final String DEFAULT_PROVIDER_IMPL_SESSION = "com.wikantik.spi.SessionSPIDefaultImpl";

    // default values — properties is a local, not a field: nothing outside this static
    // initializer and init() ever reads it (there's no public properties() accessor),
    // so a field would only be a SingularField (PMD).
    private static final Properties DEFAULT_PROPERTIES = PropertyReader.getDefaultProperties();
    private static volatile AclsSPI aclsSPI = getSPI( AclsSPI.class, DEFAULT_PROPERTIES, PROP_PROVIDER_IMPL_ACLS, DEFAULT_PROVIDER_IMPL_ACLS );
    private static volatile ContentsSPI contentsSPI = getSPI( ContentsSPI.class, DEFAULT_PROPERTIES, PROP_PROVIDER_IMPL_CONTENTS, DEFAULT_PROVIDER_IMPL_CONTENTS );
    private static volatile ContextSPI contextSPI = getSPI( ContextSPI.class, DEFAULT_PROPERTIES, PROP_PROVIDER_IMPL_CONTEXT, DEFAULT_PROVIDER_IMPL_CONTEXT );
    private static volatile EngineSPI engineSPI = getSPI( EngineSPI.class, DEFAULT_PROPERTIES, PROP_PROVIDER_IMPL_ENGINE, DEFAULT_PROVIDER_IMPL_ENGINE );
    private static volatile SessionSPI sessionSPI = getSPI( SessionSPI.class, DEFAULT_PROPERTIES, PROP_PROVIDER_IMPL_SESSION, DEFAULT_PROVIDER_IMPL_SESSION );

    /**
     * Loads the wiki properties of the web application and re-selects every SPI implementation from them.
     *
     * @param context the servlet context of the web application
     * @return the wiki properties that were read
     * @throws ProviderNotFoundException if a configured implementation class is not registered with {@link ServiceLoader}
     */
    public static Properties init( final ServletContext context ) {
        final Properties properties = PropertyReader.loadWebAppProps( context );
        aclsSPI = getSPI( AclsSPI.class, properties, PROP_PROVIDER_IMPL_ACLS, DEFAULT_PROVIDER_IMPL_ACLS );
        contentsSPI = getSPI( ContentsSPI.class, properties, PROP_PROVIDER_IMPL_CONTENTS, DEFAULT_PROVIDER_IMPL_CONTENTS );
        contextSPI = getSPI( ContextSPI.class, properties, PROP_PROVIDER_IMPL_CONTEXT, DEFAULT_PROVIDER_IMPL_CONTEXT );
        engineSPI = getSPI( EngineSPI.class, properties, PROP_PROVIDER_IMPL_ENGINE, DEFAULT_PROVIDER_IMPL_ENGINE );
        sessionSPI = getSPI( SessionSPI.class, properties, PROP_PROVIDER_IMPL_SESSION, DEFAULT_PROVIDER_IMPL_SESSION );
        return properties;
    }

    /**
     * Access to {@link AclsSPI} operations.
     *
     * @return {@link AclsSPI} operations.
     */
    public static AclsSPI acls() {
        return aclsSPI;
    }

    /**
     * Access to {@link ContentsSPI} operations.
     *
     * @return {@link ContentsSPI} operations.
     */
    public static ContentsSPI contents() {
        return contentsSPI;
    }

    /**
     * Access to {@link ContextSPI} operations.
     *
     * @return {@link ContextSPI} operations.
     */
    public static ContextSPI context() {
        return contextSPI;
    }

    /**
     * Access to {@link EngineSPI} operations.
     *
     * @return {@link EngineSPI} operations.
     */
    public static EngineSPI engine() {
        return engineSPI;
    }

    /**
     * Access to {@link SessionSPI} operations.
     *
     * @return {@link SessionSPI} operations.
     */
    @SuppressFBWarnings( value = "MS_EXPOSE_REP",
            justification = "Intentional: SessionSPI is a shared static service-provider instance by design." )
    public static SessionSPI session() {
        return sessionSPI;
    }

    static < SPI > SPI getSPI( final Class< SPI > spi, final Properties props, final String prop, final String defValue ) {
        final String providerImpl = TextUtil.getStringProperty( props, prop, defValue );
        final ServiceLoader< SPI > loader = ServiceLoader.load( spi );
        for( final SPI provider : loader ) {
            if( providerImpl.equals( provider.getClass().getName() ) ) {
                return provider;
            }
        }
        throw new ProviderNotFoundException( spi.getName() + " provider not found" );
    }

}
