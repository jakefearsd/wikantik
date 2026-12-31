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
package com.wikantik.rest;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/** Test helper: the thread-context fields of every reader event logged while an action runs. */
final class ReaderEventCapture {

    private ReaderEventCapture() {
    }

    static List< Map< String, String > > capture( final ThrowingRunnable action ) throws Exception {
        return capture( ReaderEvents.LOGGER_NAME, action );
    }

    /** As {@link #capture(ThrowingRunnable)}, for the events of another logger. */
    static List< Map< String, String > > capture( final String logger, final ThrowingRunnable action )
            throws Exception {
        final List< Map< String, String > > events = new CopyOnWriteArrayList<>();
        final LoggerContext ctx = ( LoggerContext ) org.apache.logging.log4j.LogManager.getContext( false );
        final AbstractAppender appender = new AbstractAppender( "ReaderEventCapture", null, null, true,
                Property.EMPTY_ARRAY ) {
            @Override
            public void append( final LogEvent event ) {
                events.add( Map.copyOf( event.getContextData().toMap() ) );
            }
        };
        final LoggerConfig own = LoggerConfig.newBuilder().withLoggerName( logger )
                .withLevel( Level.ALL ).withAdditivity( false ).withConfig( ctx.getConfiguration() ).build();
        appender.start();
        own.addAppender( appender, Level.ALL, null );
        ctx.getConfiguration().addLogger( logger, own );
        ctx.updateLoggers();
        try {
            action.run();
        } finally {
            ctx.getConfiguration().removeLogger( logger );
            ctx.updateLoggers();
            appender.stop();
        }
        return events;
    }

    @FunctionalInterface
    interface ThrowingRunnable {
        void run() throws Exception;
    }
}
