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
package com.wikantik.testing;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.AppenderRef;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Captures one class's log events at {@code level} and above while open. The class gets its own non-additive logger
 * config for the duration (opened to {@code level}, whatever an earlier test in the JVM left behind), which is removed
 * again on {@link #close()}, so the events reach only this capture and the build log stays quiet.
 */
public final class LogCapture implements AutoCloseable {

    private final List< LogEvent > events = new CopyOnWriteArrayList<>();
    private final LoggerContext ctx;
    private final Configuration cfg;
    private final String loggerName;
    private final LoggerConfig previous;
    private final AbstractAppender appender;

    /** Starts capturing {@code c}'s events at {@code level} and above. */
    public LogCapture( final Class< ? > c, final Level level ) {
        this( c.getName(), level );
    }

    /** Starts capturing the events of the logger named {@code name} (e.g. an event logger) at {@code level} and above. */
    public LogCapture( final String name, final Level level ) {
        loggerName = name;
        ctx = ( LoggerContext ) LogManager.getContext( false );
        cfg = ctx.getConfiguration();
        appender = new AbstractAppender( "logCapture-" + name + "-" + System.identityHashCode( this ),
                null, null, true, Property.EMPTY_ARRAY ) {
            @Override
            public void append( final LogEvent e ) {
                events.add( e.toImmutable() );
            }
        };
        appender.start();
        final LoggerConfig existing = cfg.getLoggers().get( loggerName );
        previous = existing;
        if( existing != null ) {
            cfg.removeLogger( loggerName );
        }
        final LoggerConfig lc = LoggerConfig.newBuilder().setAdditivity( false ).setLevel( level )
                .setLoggerName( loggerName ).setIncludeLocation( "false" ).setRefs( new AppenderRef[ 0 ] )
                .setConfig( cfg ).build();
        lc.addAppender( appender, level, null );
        cfg.addLogger( loggerName, lc );
        ctx.updateLoggers();
    }

    /** Every captured event, in order. */
    public List< LogEvent > events() {
        return List.copyOf( events );
    }

    /** The captured events at exactly {@code level}. */
    public List< LogEvent > at( final Level level ) {
        return events.stream().filter( e -> e.getLevel() == level ).toList();
    }

    @Override
    public void close() {
        cfg.removeLogger( loggerName );
        if( previous != null ) {
            cfg.addLogger( loggerName, previous );
        }
        ctx.updateLoggers();
        appender.stop();
    }
}
