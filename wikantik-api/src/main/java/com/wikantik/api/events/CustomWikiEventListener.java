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
package com.wikantik.api.events;

import com.wikantik.api.core.Engine;
import com.wikantik.api.engine.Initializable;
import com.wikantik.event.WikiEventListener;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A {@link WikiEventListener} that is discovered through {@link java.util.ServiceLoader} when the Engine starts, is given
 * the Engine and the wiki properties through {@link Initializable#initialize(Engine, Properties)}, and is then registered
 * on the object returned by {@link #client()}. {@link Engine#start(Properties)} does the discovery and registration.
 *
 * @param  <T> the type of the events' source.
 */
public interface CustomWikiEventListener< T > extends WikiEventListener, Initializable {

    /**
     * Internal mutable backing list for registered listeners. It is public only because interface fields must be: do not
     * use it directly; use {@link #listeners()}, {@link #addListener(CustomWikiEventListener)}, and {@link #clearListeners()}.
     * {@link WikiEventListener}s are stored on a {@code List< WeakReference >} so we use this List
     * to strong-reference custom event listeners. A copy-on-write list, so listeners may be added while another
     * thread iterates a {@link #listeners()} view.
     */
    @SuppressFBWarnings( value = "MS_OOI_PKGPROTECT",
            justification = "Interface static mutable state is the registry for custom listeners; access is mediated by addListener/clearListeners/listeners()." )
    List< CustomWikiEventListener< ? > > LISTENERS = new CopyOnWriteArrayList<>();

    /**
     * Returns an unmodifiable view of the registered custom event listeners. It is live: it shows later registrations.
     *
     * @return an unmodifiable list of listeners
     */
    static List< CustomWikiEventListener< ? > > listeners() {
        return Collections.unmodifiableList( LISTENERS );
    }

    /**
     * Registers a custom event listener, adding a strong reference to prevent garbage collection.
     *
     * @param listener the listener to register
     */
    static void addListener( final CustomWikiEventListener< ? > listener ) {
        LISTENERS.add( listener );
    }

    /**
     * Removes all registered custom event listeners.
     */
    static void clearListeners() {
        LISTENERS.clear();
    }

    /**
     * Returns the object of the events' source. Typically, it will be obtained on the
     * {@link Initializable#initialize(Engine, Properties)} method, and returned here.
     *
     * @return the object of the events' source.
     */
    T client();

}
