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

import com.wikantik.HttpMockFactory;
import jakarta.servlet.ServletContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.support.GenericApplicationContext;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class EngineServiceRegistryTest {

    interface Foo {}
    static final class FooImpl implements Foo {}

    @Test
    void getReturnsRegisteredInstanceAndNullWhenAbsent() {
        final EngineServiceRegistry reg = new EngineServiceRegistry();
        final FooImpl impl = new FooImpl();
        reg.put( Foo.class, impl );
        assertSame( impl, reg.get( Foo.class ) );
        assertNull( reg.get( Runnable.class ) );
    }

    @Test
    void putOverwritesPriorValue() {
        final EngineServiceRegistry reg = new EngineServiceRegistry();
        final FooImpl a = new FooImpl();
        final FooImpl b = new FooImpl();
        reg.put( Foo.class, a );
        reg.put( Foo.class, b );
        assertSame( b, reg.get( Foo.class ) );
    }

    @Test
    void putAcceptsNullValue() {
        final EngineServiceRegistry reg = new EngineServiceRegistry();
        reg.put( Foo.class, null );
        assertNull( reg.get( Foo.class ) );
    }

    @Test
    void identitySemanticsNoSubtypeLookup() {
        final EngineServiceRegistry reg = new EngineServiceRegistry();
        final FooImpl impl = new FooImpl();
        reg.put( FooImpl.class, impl );
        assertNull( reg.get( Foo.class ) );   // interface key was never written
        assertSame( impl, reg.get( FooImpl.class ) );
    }

    // ----------------------------------------------------------------------------------------------------------------
    // Creation
    // ----------------------------------------------------------------------------------------------------------------

    @Test
    void aServiceIsUnknownUntilItsConstructorHasReturned() throws Exception {
        final EngineServiceRegistry reg = new EngineServiceRegistry();
        final List< Foo > seenWhileConstructed = new ArrayList<>();
        final FooImpl made = new FooImpl();
        final Foo created = reg.create( Foo.class, () -> {
            seenWhileConstructed.add( reg.get( Foo.class ) );
            return made;
        } );
        assertSame( made, created );
        assertEquals( Collections.singletonList( null ), seenWhileConstructed );
        assertSame( made, reg.get( Foo.class ) );
    }

    @Test
    void aFailedConstructionThrowsTheOriginalAndIsNotTriedAgain() {
        final GenericApplicationContext application = new GenericApplicationContext();
        final EngineServiceRegistry reg = EngineServiceRegistry.in( contextOf( application ) );
        final AtomicInteger attempts = new AtomicInteger();
        for ( final Throwable failure : List.of( new ClassNotFoundException( "a" ), new IllegalStateException( "b" ),
                new BeanCreationException( Foo.class.getName(), "one of Spring's own" ), new NoClassDefFoundError( "c" ) ) ) {
            attempts.set( 0 );
            assertSame( failure, assertThrows( failure.getClass(), () -> reg.create( Foo.class, () -> {
                attempts.incrementAndGet();
                if ( failure instanceof Error e ) {
                    throw e;
                }
                throw ( Exception ) failure;
            } ) ) );
            assertNull( reg.get( Foo.class ) );
        }
        application.refresh();
        assertThrows( NoSuchBeanDefinitionException.class, () -> application.getBean( Foo.class ) );
        assertEquals( 1, attempts.get(), "Spring does not try to create the missing service either" );
    }

    @Test
    void creatingAServiceThatExistsReplacesItOnceTheNewOneIsThere() throws Exception {
        final EngineServiceRegistry reg = new EngineServiceRegistry();
        final FooImpl first = new FooImpl();
        final FooImpl second = new FooImpl();
        reg.put( Foo.class, first );
        reg.create( Foo.class, () -> {
            assertSame( first, reg.get( Foo.class ) );
            return second;
        } );
        assertSame( second, reg.get( Foo.class ) );
    }

    @Test
    void aConstructorMayRegisterOtherServices() throws Exception {
        final EngineServiceRegistry reg = new EngineServiceRegistry();
        final Runnable other = () -> { };
        reg.create( Foo.class, () -> {
            reg.put( Runnable.class, other );
            return new FooImpl();
        } );
        assertSame( other, reg.get( Runnable.class ) );
        assertNotNull( reg.get( Foo.class ) );
    }

    // ----------------------------------------------------------------------------------------------------------------
    // Replacing
    // ----------------------------------------------------------------------------------------------------------------

    /** Closeable in every way Spring looks for. */
    static final class Closeable implements Foo, AutoCloseable, DisposableBean {
        final AtomicInteger closed = new AtomicInteger();

        @Override
        public void close() {
            closed.incrementAndGet();
        }

        @Override
        public void destroy() {
            closed.incrementAndGet();
        }

        public void shutdown() {
            closed.incrementAndGet();
        }
    }

    /** What stage 3 calls a controller: gets its services through the constructor. */
    static final class Consumer implements AutoCloseable {
        final Foo foo;
        boolean closed;

        public Consumer( final Foo foo ) {
            this.foo = foo;
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    @Test
    void replacingAServiceClosesNeitherItNorTheBeansThatUseIt() throws Exception {
        final GenericApplicationContext application = new GenericApplicationContext();
        final EngineServiceRegistry reg = EngineServiceRegistry.in( contextOf( application ) );
        application.registerBean( Consumer.class );
        final Closeable created = reg.create( Closeable.class, Closeable::new );
        final Closeable first = new Closeable();
        reg.put( Foo.class, first );
        application.refresh();
        final Consumer consumer = application.getBean( Consumer.class );
        assertSame( first, consumer.foo );

        final FooImpl second = new FooImpl();
        reg.put( Foo.class, second );
        reg.put( Closeable.class, new Closeable() );
        assertSame( second, application.getBean( Foo.class ) );
        assertSame( consumer, application.getBean( Consumer.class ) );

        reg.put( Foo.class, null );
        assertThrows( NoSuchBeanDefinitionException.class, () -> application.getBean( Foo.class ) );
        assertNull( application.getBeanProvider( Foo.class ).getIfAvailable() );

        assertEquals( 0, first.closed.get() );
        assertEquals( 0, created.closed.get() );
        assertFalse( consumer.closed );
    }

    @Test
    void anotherThreadSeesTheOldServiceOrTheNewOneButNeverNone() throws Exception {
        final EngineServiceRegistry reg = new EngineServiceRegistry();
        reg.put( Foo.class, new FooImpl() );
        final AtomicBoolean stop = new AtomicBoolean();
        final AtomicInteger missing = new AtomicInteger();
        final Thread reader = new Thread( () -> {
            while ( !stop.get() ) {
                if ( reg.get( Foo.class ) == null ) {
                    missing.incrementAndGet();
                }
            }
        } );
        reader.start();
        for ( int i = 0; i < 20_000; i++ ) {
            reg.put( Foo.class, new FooImpl() );
        }
        stop.set( true );
        reader.join();
        assertEquals( 0, missing.get() );
    }

    // ----------------------------------------------------------------------------------------------------------------
    // Inside a Spring application
    // ----------------------------------------------------------------------------------------------------------------

    private static ServletContext contextOf( final GenericApplicationContext application ) {
        final ServletContext context = HttpMockFactory.createServletContext( "registry" );
        context.setAttribute( EngineServiceRegistry.ROOT_CONTEXT_ATTRIBUTE, application );
        return context;
    }

    @Test
    void aServiceIsInjectedByTheTypeItIsRegisteredUnderAndNoOther() {
        final GenericApplicationContext application = new GenericApplicationContext();
        final EngineServiceRegistry reg = EngineServiceRegistry.in( contextOf( application ) );
        application.refresh();
        reg.put( FooImpl.class, new FooImpl() );
        reg.put( Foo.class, new Closeable() );
        reg.put( Runnable.class, () -> { } );

        assertSame( reg.get( Foo.class ), application.getBean( Foo.class ), "the interface means the service registered as such" );
        assertSame( reg.get( FooImpl.class ), application.getBean( FooImpl.class ) );
        assertSame( reg.get( Runnable.class ), application.getBean( Runnable.class ) );
        assertThrows( NoSuchBeanDefinitionException.class, () -> application.getBean( Closeable.class ) );
        assertThrows( NoSuchBeanDefinitionException.class, () -> application.getBean( AutoCloseable.class ) );
    }

    @Test
    void anApplicationHoldsTheServicesOfOneEngineOnly() {
        final GenericApplicationContext application = new GenericApplicationContext();
        final ServletContext context = contextOf( application );
        final EngineServiceRegistry first = EngineServiceRegistry.in( context );
        final EngineServiceRegistry second = EngineServiceRegistry.in( context );
        application.refresh();
        final Foo ofFirst = new FooImpl();
        first.put( Foo.class, ofFirst );
        assertNull( second.get( Foo.class ) );
        second.put( Foo.class, new FooImpl() );
        assertSame( ofFirst, first.get( Foo.class ) );
        assertSame( ofFirst, application.getBean( Foo.class ) );
    }

    @Test
    void withoutAnApplicationTheRegistryKeepsToItself() {
        final EngineServiceRegistry noContext = EngineServiceRegistry.in( null );
        final EngineServiceRegistry noApplication = EngineServiceRegistry.in( HttpMockFactory.createServletContext( "plain" ) );
        noContext.put( Foo.class, new FooImpl() );
        assertNull( noApplication.get( Foo.class ) );
    }

    @Test
    void aBeanTheApplicationDefinesIsNotReplacedByAnOffer() {
        final GenericApplicationContext application = new GenericApplicationContext();
        application.registerBean( "mine", String.class, () -> "defined" );
        final EngineServiceRegistry reg = EngineServiceRegistry.in( contextOf( application ) );
        reg.offer( "mine", "offered" );
        reg.offer( "other", "offered" );
        application.refresh();
        assertEquals( "defined", application.getBean( "mine" ) );
        assertEquals( "offered", application.getBean( "other" ) );
    }

    @Test
    void closingTheApplicationClosesNoServiceAndTheRegistryGoesOnAnswering() throws Exception {
        final GenericApplicationContext application = new GenericApplicationContext();
        final EngineServiceRegistry reg = EngineServiceRegistry.in( contextOf( application ) );
        final Closeable created = reg.create( Closeable.class, Closeable::new );
        final Closeable registered = new Closeable();
        reg.put( Foo.class, registered );
        application.refresh();
        final AtomicInteger missing = new AtomicInteger();
        final AtomicBoolean stop = new AtomicBoolean();
        final Thread reader = new Thread( () -> {
            while ( !stop.get() ) {
                if ( reg.get( Foo.class ) == null ) {
                    missing.incrementAndGet();
                }
            }
        } );
        reader.start();

        application.close();

        assertSame( created, reg.get( Closeable.class ) );
        assertSame( registered, reg.get( Foo.class ) );
        assertEquals( 0, created.closed.get() );
        assertEquals( 0, registered.closed.get() );

        final FooImpl late = new FooImpl();
        reg.put( Foo.class, late );
        reg.put( Runnable.class, () -> { } );
        stop.set( true );
        reader.join();
        assertEquals( 0, missing.get(), "no gap while Spring forgets its beans" );
        assertSame( late, reg.get( Foo.class ) );
        assertNotNull( reg.get( Runnable.class ) );
        assertEquals( "late", reg.create( String.class, () -> "late" ) );
        assertEquals( "late", reg.get( String.class ) );
    }

    /** Spring creates its beans on another thread at the worst moment: as soon as it knows of them. */
    @Test
    void registeringAServiceWhileSpringCreatesItsBeansDoesNotFail() {
        final DefaultListableBeanFactory eager = new DefaultListableBeanFactory() {
            @Override
            public void registerBeanDefinition( final String name, final BeanDefinition definition ) {
                super.registerBeanDefinition( name, definition );
                getBean( FACTORY_BEAN_PREFIX + name );
            }
        };
        final GenericApplicationContext application = new GenericApplicationContext( eager );
        final EngineServiceRegistry reg = EngineServiceRegistry.in( contextOf( application ) );
        final Foo service = new FooImpl();
        reg.put( Foo.class, service );
        assertSame( service, reg.get( Foo.class ) );
        assertSame( service, eager.getBean( Foo.class ) );
    }

    /** Spring's list of its beans is one it made earlier when a service was registered while it made that list. */
    @Test
    void aServiceSpringHasNotListedOutlivesTheApplicationToo() {
        final AtomicBoolean listIsOld = new AtomicBoolean();
        final DefaultListableBeanFactory forgetful = new DefaultListableBeanFactory() {
            @Override
            public String[] getBeanDefinitionNames() {
                return listIsOld.get() ? new String[ 0 ] : super.getBeanDefinitionNames();
            }
        };
        final GenericApplicationContext application = new GenericApplicationContext( forgetful );
        final EngineServiceRegistry reg = EngineServiceRegistry.in( contextOf( application ) );
        application.refresh();
        final Foo service = new FooImpl();
        reg.put( Foo.class, service );
        listIsOld.set( true );
        application.close();
        assertSame( service, reg.get( Foo.class ) );
    }
}
