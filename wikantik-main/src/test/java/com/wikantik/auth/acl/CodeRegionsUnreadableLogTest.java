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
package com.wikantik.auth.acl;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.AppenderRef;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A text whose code regions cannot be found fails closed in {@link EnforcedAclDirectives.CodeRegions}, with a log line. */
class CodeRegionsUnreadableLogTest {

    @Test
    void anUnreadableTextIsLoggedNotSwallowed() throws Exception {
        final List< String > lines = new CopyOnWriteArrayList<>();
        final AbstractAppender appender = new AbstractAppender( "codeRegionsUnreadableLogTest", null, null, true,
                Property.EMPTY_ARRAY ) {
            @Override
            public void append( final LogEvent e ) {
                lines.add( e.getMessage().getFormattedMessage() );
            }
        };
        appender.start();
        final LoggerContext ctx = ( LoggerContext ) LogManager.getContext( false );
        final Configuration config = ctx.getConfiguration();
        final String name = EnforcedAclDirectives.class.getName();
        final LoggerConfig lc = LoggerConfig.newBuilder().setAdditivity( false ).setLevel( Level.DEBUG ).setLoggerName( name )
                .setIncludeLocation( "false" ).setRefs( new AppenderRef[ 0 ] ).setConfig( config ).build();
        lc.addAppender( appender, Level.DEBUG, null );
        config.addLogger( name, lc );
        ctx.updateLoggers();
        try {
            final String text = "[{ALLOW view All}]\n\n" + "- ".repeat( 40_000 );
            final AtomicReference< Boolean > inCode = new AtomicReference<>();
            final AtomicReference< Throwable > failure = new AtomicReference<>();
            final Thread t = new Thread( null, () -> {
                try {
                    inCode.set( new EnforcedAclDirectives.CodeRegions( text ).contains( 0 ) );
                } catch ( final Throwable e ) {
                    failure.set( e );
                }
            }, "request", 1L << 20 );
            t.start();
            t.join();
            assertNull( failure.get() );
            assertFalse( inCode.get(), "nothing can be told to be code: fail closed" );
            assertTrue( lines.stream().anyMatch( l -> l.contains( "code regions" ) && l.contains( String.valueOf( text.length() ) ) ),
                    "the unreadable text is logged with its size: " + lines );
        } finally {
            config.removeLogger( name );
            ctx.updateLoggers();
            appender.stop();
        }
    }
}
