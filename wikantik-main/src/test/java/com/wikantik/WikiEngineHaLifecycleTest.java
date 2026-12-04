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
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.event.WikiEngineEvent;
import com.wikantik.event.WikiEventListener;
import com.wikantik.event.WikiEventManager;
import com.wikantik.ha.HaRuntime;
import com.wikantik.jdbc.guard.WriteGuard;
import com.wikantik.jdbc.guard.WriteGuards;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

/** The engine owns its HA runtime: a failed start releases it, and shutdown releases it last. */
class WikiEngineHaLifecycleTest {

    private static final WriteGuard CLOSED = new WriteGuard() {
        @Override public boolean isOpen() { return false; }
        @Override public String describe() { return "test-closed"; }
    };

    private WriteGuards.Installed sentinel;
    private HaRuntime runtimeBefore;

    @BeforeEach
    void installSentinel() {
        runtimeBefore = HaRuntime.current();
        sentinel = WriteGuards.install( CLOSED );
    }

    @AfterEach
    void removeSentinel() {
        sentinel.close();
    }

    private static Properties isolatedProps( final String label ) {
        final Properties props = TestEngine.getTestProperties();
        final String suffix = "halifecycle-" + label + "-" + System.nanoTime();
        props.setProperty( "wikantik.fileSystemProvider.pageDir", "target/" + suffix + "/pages" );
        props.setProperty( "wikantik.basicAttachmentProvider.storageDir", "target/" + suffix + "/attachments" );
        props.setProperty( "wikantik.workDir", "target/" + suffix + "/work" );
        props.put( com.wikantik.auth.AuthenticationManager.PROP_LOGIN_THROTTLING, "false" );
        return props;
    }

    @Test
    void aFailedStartReleasesTheRuntimeAndItsGuard() {
        final Properties props = isolatedProps( "fail" );
        props.setProperty( Engine.PROP_URLCONSTRUCTOR, "TotallyBogusUrlConstructorClassName12345" );
        assertThrows( Exception.class, () -> new WikiEngine( props ) );
        assertSame( CLOSED, WriteGuards.current() );
        assertSame( runtimeBefore, HaRuntime.current() );
    }

    @Test
    void shutdownKeepsTheEngineGuardUntilTheLastStep() throws Exception {
        final WikiEngine engine = WikiEngine.getInstance(
                com.wikantik.HttpMockFactory.createServletContext( "ha-lifecycle-shutdown" ), isolatedProps( "shutdown" ) );
        assertSame( WriteGuard.OPEN, WriteGuards.current() );
        final List< WriteGuard > seen = new ArrayList<>();
        final WikiEventListener l = e -> {
            if ( e instanceof WikiEngineEvent ev && ev.getType() == WikiEngineEvent.SHUTDOWN ) seen.add( WriteGuards.current() );
        };
        WikiEventManager.addWikiEventListener( engine, l );
        engine.shutdown();
        assertEquals( List.of( WriteGuard.OPEN ), seen );
        assertSame( CLOSED, WriteGuards.current() );
        assertSame( runtimeBefore, HaRuntime.current() );
    }
}
