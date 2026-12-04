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
package com.wikantik.ha;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Writes deferred from a standby boot, run in registration order when this container is promoted. */
public final class PromotionTasks {

    private static final Logger LOG = LogManager.getLogger( PromotionTasks.class );

    private record Task( String name, Runnable body ) { }

    private final List< Task > tasks = new CopyOnWriteArrayList<>();

    public void register( final String name, final Runnable task ) {
        tasks.add( new Task( name, task ) );
    }

    public List< String > names() {
        final List< String > names = new ArrayList<>();
        for ( final Task t : tasks ) names.add( t.name() );
        return names;
    }

    /** Runs every task in registration order; a failing task is logged by name and never stops the rest. */
    public void runAll() {
        for ( final Task t : tasks ) {
            try {
                t.body().run();
            } catch ( final RuntimeException e ) {
                LOG.warn( "Promotion task '{}' failed: {}", t.name(), e.getMessage(), e );
            }
        }
    }
}
