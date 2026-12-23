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
package com.wikantik.core.registry;

import jakarta.servlet.ServletContext;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.ConfigurableApplicationContext;

import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * One engine's services, kept as beans in a Spring bean factory and looked up by the type they were registered under.
 * It references no concrete service type; when a subsystem snapshot must be rebuilt after a swap stays with the engine
 * ({@code EngineSubsystems.SNAPSHOT_REBUILDERS}).
 *
 * <p>The factory is the application's own when the engine runs inside one ({@link #in}), so a controller can ask for
 * {@code PageManager} in its constructor; otherwise it is private to this engine, and engines in one JVM never see
 * each other's services. What the wiki relies on, and a plain singleton would not give:</p>
 * <ul>
 *   <li><b>A lookup never creates anything.</b> {@link #get} answers {@code null} for a service that does not exist
 *       yet. The key is the exact type: a subtype or supertype does not match. It costs one map lookup, because it is
 *       on the path of every request.</li>
 *   <li><b>Replacing a service touches nothing else.</b> Spring can only replace a singleton by destroying it and every
 *       bean that was given it. So the singleton is a holder, a {@link FactoryBean} that hands out the current service,
 *       and {@link #put} changes what it holds: other threads see the old service or the new one, never none.</li>
 *   <li><b>Spring never closes a service.</b> The holder has no destroy method. Stopping is the job of
 *       {@code EngineServiceLifecycle}, whose order matters.</li>
 *   <li><b>The services outlive the beans.</b> A closing application context forgets its singletons before the container
 *       stops the engine, and the engine needs its services to stop. They are kept here from then on.</li>
 * </ul>
 *
 * <p>Thread-safe. Services are still created on the start-up thread only, one after another.</p>
 */
public final class EngineServiceRegistry {

    private static final Logger LOG = LogManager.getLogger( EngineServiceRegistry.class );

    /** Where Spring leaves the application context on the servlet context (a constant of spring-web, not needed here). */
    static final String ROOT_CONTEXT_ATTRIBUTE = "org.springframework.web.context.WebApplicationContext.ROOT";

    /** The bean that marks a factory as holding one engine's services. */
    private static final String MARKER = EngineServiceRegistry.class.getName();

    private final DefaultListableBeanFactory beans;

    /**
     * Held while a service gets its bean, by {@link #create} too: Spring's own lock is taken inside, and two threads
     * that take the two in a different order would block each other.
     */
    private final Object registering = new Object();

    /** The holders by bean name once Spring is about to forget them; {@code null} until then. */
    private volatile Map< String, ServiceBean< ? > > kept;

    /** Keeps the services in a bean factory of their own: for tests, command-line tools and any engine without an application. */
    public EngineServiceRegistry() {
        this( new DefaultListableBeanFactory() );
    }

    private EngineServiceRegistry( final DefaultListableBeanFactory beans ) {
        this.beans = beans;
        beans.registerSingleton( MARKER, this );
        beans.registerDisposableBean( MARKER, this::keepServices );
    }

    /**
     * A registry over the bean factory of the Spring application {@code context} belongs to, or over a private one when
     * there is no application or its factory already holds the services of another engine.
     *
     * @param context the servlet context, or {@code null}
     */
    public static EngineServiceRegistry in( final ServletContext context ) {
        if ( context != null && context.getAttribute( ROOT_CONTEXT_ATTRIBUTE ) instanceof ConfigurableApplicationContext application
                && application.getBeanFactory() instanceof DefaultListableBeanFactory shared ) {
            synchronized ( shared ) {
                if ( !shared.containsSingleton( MARKER ) ) {
                    return new EngineServiceRegistry( shared );
                }
            }
            LOG.warn( "The application already has a wiki engine; the services of this one are not its beans" );
        }
        return new EngineServiceRegistry();
    }

    /** Offers {@code bean} under {@code name}, unless the application defines a bean of that name itself. */
    public void offer( final String name, final Object bean ) {
        synchronized ( registering ) {
            if ( !beans.containsBean( name ) ) {
                beans.registerSingleton( name, bean );
            }
        }
    }

    /**
     * Has Spring create the service {@code type} with {@code constructor}, on this thread. {@link #get} answers
     * {@code null} for it until the constructor has returned, and the service from then on.
     *
     * @return the new service
     * @throws Exception exactly what {@code constructor} threw, not Spring's exception around it: start-up diagnostics
     *                   tell the types apart. The service then does not exist, and nothing tries again.
     */
    public < T > T create( final Class< T > type, final Callable< T > constructor ) throws Exception {
        synchronized ( registering ) {
            if ( kept != null || holder( type ) != null ) {
                final T replacement = constructor.call();
                put( type, replacement );
                return replacement;
            }
            final Construction< T > construction = new Construction<>( type, constructor );
            final String name = type.getName();
            beans.registerBeanDefinition( name, definition( type, construction ) );
            try {
                beans.getBean( BeanFactory.FACTORY_BEAN_PREFIX + name );
            } catch ( final BeansException e ) {
                beans.removeBeanDefinition( name );
                throw construction.failureOr( e );
            }
            return construction.holder.service;
        }
    }

    /**
     * Registers {@code impl} under {@code type}, in place of the service there, if any. The old one is not closed, and
     * who was given it keeps it. {@code null} takes the service away.
     */
    public < T > void put( final Class< T > type, final T impl ) {
        ServiceBean< T > holder = holder( type );
        if ( holder == null && impl != null ) {
            synchronized ( registering ) {
                holder = holder( type );
                if ( holder == null ) {
                    register( type, new ServiceBean<>( type, impl ) );
                    return;
                }
            }
        }
        if ( holder != null ) {
            holder.service = impl;
        }
    }

    /** The service registered under exactly {@code type}, or {@code null}; never creates one. */
    public < T > T get( final Class< T > type ) {
        final ServiceBean< T > holder = holder( type );
        return holder == null ? null : holder.service;
    }

    @SuppressWarnings( "unchecked" )
    private < T > ServiceBean< T > holder( final Class< T > type ) {
        final String name = type.getName();
        // Asks for the existing singleton only; getBean would create one.
        Object bean = beans.getSingleton( name );
        if ( bean == null ) {
            final Map< String, ServiceBean< ? > > forgotten = kept;
            bean = forgotten == null ? null : forgotten.get( name );
        }
        return bean instanceof ServiceBean< ? > holder ? ( ServiceBean< T > ) holder : null;
    }

    private < T > void register( final Class< T > type, final ServiceBean< T > holder ) {
        final Map< String, ServiceBean< ? > > forgotten = kept;
        if ( forgotten != null ) {
            forgotten.put( type.getName(), holder );
            return;
        }
        beans.registerBeanDefinition( type.getName(), definition( type, () -> holder ) );
        beans.registerSingleton( type.getName(), holder );
    }

    /** The bean of a service: found by the type it is registered under, whatever else its class implements. */
    private static AbstractBeanDefinition definition( final Class< ? > type, final Supplier< ? extends ServiceBean< ? > > holder ) {
        final RootBeanDefinition definition = new RootBeanDefinition( ServiceBean.class );
        definition.setInstanceSupplier( holder );
        // Tells Spring the type without asking the holder, which may not exist yet.
        definition.setAttribute( FactoryBean.OBJECT_TYPE_ATTRIBUTE, type );
        // Where one service is registered under an interface and again under its class, the interface means the former.
        definition.setPrimary( type.isInterface() );
        definition.setDestroyMethodName( "" );
        return definition;
    }

    /** The bean factory is closing: takes over the holders before it forgets them. */
    private void keepServices() {
        synchronized ( registering ) {
            final Map< String, ServiceBean< ? > > all = new ConcurrentHashMap<>();
            for ( final String name : beans.getBeanDefinitionNames() ) {
                if ( beans.getSingleton( name ) instanceof ServiceBean< ? > holder ) {
                    all.put( name, holder );
                }
            }
            kept = all;
        }
    }

    /** What Spring holds as the singleton: hands out the service of the moment, so it is not cached ({@link #isSingleton}). */
    private static final class ServiceBean< T > implements FactoryBean< T > {

        private final Class< T > type;
        private volatile T service;

        ServiceBean( final Class< T > type, final T service ) {
            this.type = type;
            this.service = service;
        }

        @Override
        public T getObject() {
            return service;
        }

        @Override
        public Class< ? > getObjectType() {
            return type;
        }

        @Override
        public boolean isSingleton() {
            return false;
        }
    }

    /** Runs a constructor for Spring, at most once, and remembers what it threw. */
    private static final class Construction< T > implements Supplier< ServiceBean< T > > {

        private final Class< T > type;
        private final Callable< T > constructor;
        private ServiceBean< T > holder;
        private Throwable failure;

        Construction( final Class< T > type, final Callable< T > constructor ) {
            this.type = type;
            this.constructor = constructor;
        }

        @Override
        @SuppressWarnings( "PMD.AvoidCatchingThrowable" ) // whatever it is, create() throws it on
        public ServiceBean< T > get() {
            if ( holder == null ) {
                try {
                    holder = new ServiceBean<>( type, constructor.call() );
                } catch ( final Throwable e ) {
                    failure = e;
                    throw new IllegalStateException( "Could not construct " + type.getName(), e );
                }
            }
            return holder;
        }

        /** What the constructor threw, or {@code other} when it did not get that far; an {@link Error} is thrown at once. */
        Exception failureOr( final BeansException other ) {
            if ( failure instanceof Error error ) {
                throw error;
            }
            return failure == null ? other : ( Exception ) failure;
        }
    }
}
