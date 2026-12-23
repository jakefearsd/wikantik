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

import com.wikantik.api.core.Engine;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.ReferenceManager;
import com.wikantik.api.managers.SystemPageRegistry;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.AuthorizationManager;
import com.wikantik.auth.UserManager;
import com.wikantik.auth.acl.AclManager;
import com.wikantik.auth.authorize.GroupManager;
import com.wikantik.cache.CachingManager;
import com.wikantik.content.PageRenamer;
import com.wikantik.content.RecentArticlesManager;
import com.wikantik.diff.DifferenceManager;
import com.wikantik.filters.FilterManager;
import com.wikantik.i18n.InternationalizationManager;
import com.wikantik.plugin.PluginManager;
import com.wikantik.render.RenderingManager;
import com.wikantik.search.SearchManager;
import com.wikantik.ui.CommandResolver;
import com.wikantik.ui.progress.ProgressManager;
import com.wikantik.url.URLConstructor;
import com.wikantik.util.ClassUtil;
import com.wikantik.util.TextUtil;
import com.wikantik.variables.VariableManager;

import java.util.List;
import java.util.Properties;

/**
 * The configuration of the engine's class-mapped managers: which type each bean is found by, which implementation is
 * asked for and what its constructor gets. {@code ini/classmappings.xml} and the {@code PROP_*_IMPL} settings still
 * decide the class that is created ({@link ClassUtil#getMappedObject}).
 *
 * <p>Plain descriptions instead of {@code @Bean} methods, for two reasons. The engine starts while Spring is still
 * starting its web server, after configuration classes have been read. And the order is part of the behaviour:
 * {@link ComponentInstaller} creates and initializes one manager after another, so each finds the earlier ones and
 * none of the later ones, whereas Spring would create a missing one on demand.</p>
 */
final class ManagerBeans {

    /** One manager: the {@code type} it is registered under, the class name asked for, and its constructor arguments. */
    record ManagerBean< T >( Class< T > type, String implementation, Object... arguments ) {

        /** A manager whose implementation is the class mapped to its type. */
        static < T > ManagerBean< T > mapped( final Class< T > type, final Object... arguments ) {
            return new ManagerBean<>( type, type.getName(), arguments );
        }
    }

    private ManagerBeans() {
    }

    /**
     * Every manager except the reference manager, in dependency order:
     * <ol>
     *   <li>core infrastructure;</li>
     *   <li>storage providers, which need the caching manager;</li>
     *   <li>utility and security managers; the security managers need the JNDI context, and the user manager eagerly
     *       initializes its user database;</li>
     *   <li>managers that depend on the earlier ones;</li>
     *   <li>rendering, which listens to the filter manager's events;</li>
     *   <li>the registry of template and system pages, found on the class path;</li>
     *   <li>recent articles, for article listing APIs and plugins.</li>
     * </ol>
     *
     * @throws ClassNotFoundException when the configured access control manager or URL constructor does not exist
     */
    static List< ManagerBean< ? > > inCreationOrder( final WikiEngine engine, final Properties props )
            throws ClassNotFoundException {
        final String aclClassName = configuredOrMapped( engine, Engine.PROP_ACL_MANAGER_IMPL, AclManager.class );
        final String urlConstructorClassName = TextUtil.getStringProperty( props, Engine.PROP_URLCONSTRUCTOR, "DefaultURLConstructor" );
        final Class< URLConstructor > urlclass = ClassUtil.findClass( "com.wikantik.url", urlConstructorClassName );
        return List.of(
            ManagerBean.mapped( CommandResolver.class, engine, props ),
            new ManagerBean<>( URLConstructor.class, urlclass.getName() ),
            ManagerBean.mapped( CachingManager.class, engine, props ),

            ManagerBean.mapped( PageManager.class, engine, props ),
            ManagerBean.mapped( AttachmentManager.class, engine, props ),

            ManagerBean.mapped( PluginManager.class, engine, props ),
            ManagerBean.mapped( DifferenceManager.class, engine, props ),
            ManagerBean.mapped( VariableManager.class, props ),
            ManagerBean.mapped( SearchManager.class, engine, props ),
            ManagerBean.mapped( AuthenticationManager.class ),
            ManagerBean.mapped( AuthorizationManager.class ),
            ManagerBean.mapped( UserManager.class ),
            ManagerBean.mapped( GroupManager.class ),

            ManagerBean.mapped( ProgressManager.class, engine ),
            new ManagerBean<>( AclManager.class, aclClassName ),
            ManagerBean.mapped( InternationalizationManager.class, engine ),
            ManagerBean.mapped( FilterManager.class, engine, props ),
            ManagerBean.mapped( PageRenamer.class, engine, props ),

            ManagerBean.mapped( RenderingManager.class ),
            ManagerBean.mapped( SystemPageRegistry.class ),
            ManagerBean.mapped( RecentArticlesManager.class ) );
    }

    /** The reference manager, which comes last: it is given every page and attachment. */
    static ManagerBean< ReferenceManager > referenceManager( final WikiEngine engine ) throws ClassNotFoundException {
        return new ManagerBean<>( ReferenceManager.class,
            configuredOrMapped( engine, Engine.PROP_REF_MANAGER_IMPL, ReferenceManager.class ), engine );
    }

    private static String configuredOrMapped( final WikiEngine engine, final String setting, final Class< ? > type )
            throws ClassNotFoundException {
        return engine.getWikiProperties().getProperty( setting, ClassUtil.getMappedClass( type.getName() ).getName() );
    }
}
