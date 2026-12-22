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

package com.wikantik.event;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 *  A singleton class that manages the addition and removal of WikiEvent listeners to a event source, as well as the firing of events
 *  to those listeners. An "event source" is the object delegating its event handling to an inner delegating class supplied by this
 *  manager. The class being serviced is considered a "client" of the delegate. The WikiEventManager operates across any number of
 *  simultaneously-existing Engines since it manages all delegation on a per-object basis. Anything that might fire a WikiEvent
 *  (or any of its subclasses) can be a client.
 *  </p>
 *
 *  <h3>Delivery contract</h3>
 *  <ul>
 *    <li><b>Synchronous.</b> {@link #fireEvent} calls every listener on the firing thread before it returns.</li>
 *    <li><b>No ordering.</b> Listeners are held in a hash-based weak set, so they are notified in no defined order
 *        (in particular, not in registration order). Do not depend on one listener running before another.</li>
 *    <li><b>Snapshot.</b> The listener set is copied under a lock and notified outside it, so a listener may add or
 *        remove listeners while handling an event; such a change takes effect from the next event.</li>
 *    <li><b>A throwing listener is isolated.</b> Any {@link Throwable} (errors included) from a listener is logged at
 *        WARN and the remaining listeners are still notified; {@code fireEvent} never rethrows it.</li>
 *    <li><b>Weak listeners.</b> A listener is held only weakly (and compared with {@code equals}/{@code hashCode}):
 *        once nothing else references it, it silently stops receiving events. Clients, on the other hand, are held
 *        strongly by their delegate until {@link #unregisterListenersFor} or {@link #shutdown}, and even
 *        {@link #isListening}, {@link #getWikiEventListeners} and {@link #fireEvent} create a delegate for a client
 *        they have not seen.</li>
 *  </ul>
 *
 *  <h3>Using a Delegate for Event Listener Management</h3>
 *  <p>
 *  Basically, rather than have all manner of client classes maintain their own listener lists, add and remove listener methods, any
 *  class wanting to attach listeners can simply request a delegate object to provide that service. The delegate handles the listener
 *  list, the add and remove listener methods. Firing events is then a matter of calling the WikiEventManager's
 *  {@link #fireEvent(Object,WikiEvent)} method, where the Object is the client. Prior to instantiating the event object, the
 *  client can call {@link #isListening(Object)} to see there are any listeners attached to its delegate.
 *  </p>
 *
 *  <h3>Adding Listeners</h3>
 *  <p>
 *  Adding a WikiEventListener to an object is very simple:
 *  </p>
 *  <pre>
 *      WikiEventManager.addWikiEventListener( object, listener );
 *  </pre>
 *
 *  <h3>Removing Listeners</h3>
 *  <p>
 *  Removing a WikiEventListener from an object is very simple:
 *  </p>
 *  <pre>
 *      WikiEventManager.removeWikiEventListener( object, listener );
 *  </pre>
 *  If you only have a reference to the listener, the following method will remove it from any clients managed by the WikiEventManager:
 *  <pre>
 *      WikiEventManager.removeWikiEventListener( listener );
 *  </pre>
 *
 *  <h3>Backward Compatibility: Replacing Existing <tt>fireEvent()</tt> Methods</h3>
 *  <p>
 *  Using one manager for all events processing permits consolidation of all event listeners and their associated methods in one place
 *  rather than having them attached to specific subcomponents of an application, and avoids a great deal of event-related cut-and-paste
 *  code. Convenience methods that call the WikiEventManager for event delegation can be written to maintain existing APIs.
 *  </p>
 *  <p>
 *  For example, an existing <tt>fireEvent()</tt> method might look something like this:
 *  </p>
 *  <pre>
 *    protected final void fireEvent( WikiEvent event ) {
 *        for( WikiEventListener listener : m_listeners ) {
 *            listener.actionPerformed( event );
 *        }
 *    }
 *  </pre>
 *  <p>
 *  One disadvantage is that the above method is supplied with event objects, which are created even when no listener exists for them.
 *  In a busy wiki with many users unused/unnecessary event creation could be considerable. Another advantage is that in addition to
 *  the iterator, there must be code to support the addition and remove of listeners. The above could be replaced with the below code
 *  (and with no necessary local support for adding and removing listeners):
 *  </p>
 *  <pre>
 *    protected final void fireEvent( int type ) {
 *        if( WikiEventManager.isListening( this ) ) {
 *            WikiEventManager.fireEvent( this, new WikiEngineEvent( this, type ) );
 *        }
 *    }
 *  </pre>
 *  <p>
 *  This only needs to be customized to supply the specific parameters for whatever WikiEvent you want to create.
 *  </p>
 *
 *  <h3 id="preloading">Preloading Listeners</h3>
 *  <p>
 *  This may be used to create listeners for objects that don't yet exist, particularly designed for embedded applications that need
 *  to be able to listen for the instantiation of an Object, by maintaining a cache of client-less WikiEvent sources that set their
 *  client upon being popped from the cache. Each time any of the methods expecting a client parameter is called with a null parameter
 *  it will preload an internal cache with a client-less delegate object that will be popped and returned in preference to creating a
 *  new object. This can have unwanted side effects if there are multiple clients populating the cache with listeners. The only check
 *  is for a Class match, so be aware if others might be populating the client-less cache with listeners.
 *  </p>
 *  <h3>Listener lifecycle</h3>
 *  <p>
 *  Note that in most cases it is not necessary to remove a listener. As of 2.4.97, the listeners are stored as WeakReferences, and
 *  will be automatically cleaned at the next garbage collection, if you no longer hold a reference to them.  Of course, until the
 *  garbage is collected, your object might still be getting events, so if you wish to avoid that, please remove it explicitly as
 *  described above.
 *  </p>
 * @since 2.4.20
 */
public final class WikiEventManager {

    private static final Logger LOG = LogManager.getLogger(WikiEventManager.class);

    /* If true, permits a WikiEventMonitor to be set. */
    private static final boolean c_permitMonitor = false;

    /* Optional listener to be used as all-event monitor. */
    private static WikiEventListener c_monitor;

    /* The Map of client object to WikiEventDelegate. */
    private final Map< Object, WikiEventDelegate > delegates = new HashMap<>();

    /* The list containing any preloaded WikiEventDelegates. */
    private final CopyOnWriteArrayList< WikiEventDelegate > preloadCache = new CopyOnWriteArrayList<>();

    /* Singleton instance of the WikiEventManager. */
    private static volatile WikiEventManager c_instance;

    /** Constructor for a WikiEventManager. */
    @SuppressFBWarnings( value = "ST_WRITE_TO_STATIC_FROM_INSTANCE_METHOD",
            justification = "Intentional singleton self-registration; the constructor is private and invoked only from getInstance()." )
    @SuppressWarnings( "PMD.AssignmentToNonFinalStatic" ) // Deliberate singleton self-registration in the private constructor.
    private WikiEventManager() {
        c_instance = this;
        LOG.debug( "instantiated WikiEventManager" );
    }

    /**
     *  As this is a singleton class, this returns the single instance of this class, creating it on first use.
     *
     *  @return A shared instance of the WikiEventManager
     */
    @SuppressFBWarnings( value = "MS_EXPOSE_REP",
            justification = "Returning the shared singleton is the defined contract of this method." )
    @SuppressWarnings( "PMD.SingletonClassReturningNewInstance" ) // `new` runs once on first call; subsequent calls return the cached instance via c_instance (set in the ctor).
    public static WikiEventManager getInstance() {
        WikiEventManager instance = c_instance;
        if( instance == null ) {
            synchronized( WikiEventManager.class ) {
                instance = c_instance;
                if( instance == null ) {
                    instance = new WikiEventManager();   // the constructor stores itself in c_instance
                    // start up any post-instantiation services here
                }
            }
        }
        return instance;
    }

    // public/API methods ......................................................

    /**
     *  Registers a WikiEventListener with a WikiEventDelegate for the provided client object.
     *
     *  <h3>Monitor Listener</h3>
     *
     *  If <tt>client</tt> is a reference to the WikiEventManager class itself and the compile-time flag {@code c_permitMonitor} is true,
     *  this attaches the listener as an all-event monitor, overwriting any previous listener (hence returning true).
     *  The flag is currently false, so this is a no-op that returns false.
     *  <p>
     *  You can remove any existing monitor by either calling this method with <tt>client</tt> as a reference to this class and the
     *  <tt>listener</tt> parameter as null, or {@link #removeWikiEventListener(Object,WikiEventListener)} with a <tt>client</tt>
     *  as a reference to this class. The <tt>listener</tt> parameter in this case is ignored.
     *
     * @param client   the client of the event source
     * @param listener the event listener
     * @return true if the listener was added (i.e., it was not already in the list and was added)
     */
    public static boolean addWikiEventListener( final Object client, final WikiEventListener listener ) {
        if( client == WikiEventManager.class ) {
            if ( c_permitMonitor ) {
                c_monitor = listener;
            }
            return c_permitMonitor;
        }
        final WikiEventDelegate delegate = getInstance().getDelegateFor(client);
        return delegate.addWikiEventListener(listener);
    }

    /**
     *  Un-registers a WikiEventListener with the WikiEventDelegate for the provided client object.
     *
     * @param client   the client of the event source
     * @param listener the event listener
     * @return true if the listener was found and removed.
     */
    public static boolean removeWikiEventListener( final Object client, final WikiEventListener listener ) {
        if ( client == WikiEventManager.class ) {
            c_monitor = null;
            return true;
        }
        final WikiEventDelegate delegate = getInstance().getDelegateFor(client);
        return delegate.removeWikiEventListener(listener);
    }

    /**
     *  Return the WikiEventListeners attached to the delegate for the supplied client. If there are no attached
     *  listeners, returns an empty Set rather than null.  Note that this will create a delegate for the client
     *  if it did not exist prior to the call.
     *
     *  <h3>NOTE</h3>
     *  <p>
     *  The result is a point-in-time copy, sorted by descending hash code (not in registration order), not a live view:
     *  listeners added, removed or garbage-collected afterwards do not show up in it. It is unmodifiable; any attempt to
     *  modify it throws an {@link java.lang.UnsupportedOperationException}.
     *  </p>
     *
     * @param client   the client of the event source
     * @return an unmodifiable Set containing the WikiEventListeners attached to the client
     * @throws java.lang.UnsupportedOperationException  if any attempt is made to modify the Set
     */
    public static Set<WikiEventListener> getWikiEventListeners( final Object client ) throws UnsupportedOperationException {
        final WikiEventDelegate delegate = getInstance().getDelegateFor(client);
        return delegate.getWikiEventListeners();
    }

    /**
     * Un-registers a WikiEventListener from any WikiEventDelegate client managed by this WikiEventManager. A true return value indicates
     * the WikiEventListener was found and removed.
     *
     * @param listener the event listener
     * @return true if the listener was found and removed.
     */
    public static boolean removeWikiEventListener( final WikiEventListener listener ) {
        boolean removed = false;
        final WikiEventManager mgr = getInstance();
        synchronized( mgr.delegates ) {
            for( final Map.Entry< Object, WikiEventDelegate > entry : mgr.delegates.entrySet() ) {
                final WikiEventDelegate delegate = entry.getValue();
                if( delegate != null && delegate.removeWikiEventListener( listener ) ) {
                    removed = true;
                }
            }
        }
        return removed;
    }

    private void removeDelegates() {
        synchronized( delegates ) {
            delegates.clear();
        }
        preloadCache.clear();
    }

    /** Drops every delegate (and so every listener) and the preload cache. The manager itself stays usable. */
    public static void shutdown() {
        getInstance().removeDelegates();
    }

    /**
     *  Removes all event delegates associated with the specified client, without affecting other clients' delegates.
     *
     * @param client the client whose delegates should be removed
     */
    public static void unregisterListenersFor( final Object client ) {
        synchronized( getInstance().delegates ) {
            getInstance().delegates.remove( client );
        }
    }

    /**
     *  Returns true if there are one or more listeners registered with the provided client Object (undelegated event source). This locates
     *  any delegate and checks to see if it has any listeners attached.
     *
     *  @param client the client Object
     *  @return True, if there is a listener for this client object.
     */
    public static boolean isListening( final Object client ) {
        return getInstance().getDelegateFor( client ).isListening();
    }

    /**
     *  Notify all listeners of the WikiEventDelegate having a registered interest in change events of the supplied WikiEvent.
     *  See the class comment for ordering and for what happens when a listener throws.
     *
     * @param client the client initiating the event.
     * @param event  the WikiEvent to fire.
     */
    public static void fireEvent( final Object client, final WikiEvent event ) {
        final WikiEventDelegate source = getInstance().getDelegateFor( client );
        source.fireEvent( event );
        if( c_monitor != null ) {
            c_monitor.actionPerformed( event );
        }
    }

    // private and utility methods .............................................

    /**
     *  Returns a WikiEventDelegate for the provided client Object. If the parameter is a class reference, will generate and return a
     *  client-less WikiEventDelegate. If the parameter is not a Class and the delegate cache contains any objects matching the Class
     *  of any delegates in the cache, the first Class-matching delegate will be used in preference to creating a new delegate.
     *  If a null parameter is supplied, this will create a client-less delegate that will attach to the first incoming client (i.e.,
     *  there will be no Class-matching requirement).
     *
     * @param client   the client Object, or alternately a Class reference
     * @return the WikiEventDelegate.
     */
    private WikiEventDelegate getDelegateFor( final Object client ) {
        synchronized( delegates ) {
            if( client == null || client instanceof Class ) { // then preload the cache
                final WikiEventDelegate delegate = new WikiEventDelegate( client );
                preloadCache.add( delegate );
                delegates.put( client, delegate );
                return delegate;
            } else if( !preloadCache.isEmpty() ) {
                // then see if any of the cached delegates match the class of the incoming client
                for( int i = preloadCache.size()-1 ; i >= 0 ; i-- ) { // start with most-recently added
                    final WikiEventDelegate delegate = preloadCache.get( i );
                    // we have a hit, so use it, but only on a client we haven't seen before
                    if( ( delegate.getClientClass() == null || delegate.getClientClass().equals( client.getClass() ) )
                            && !delegates.containsKey( client ) ) {
                        preloadCache.remove( delegate );
                        delegates.put( client, delegate );
                        return delegate;
                    }
                }
            }
            // otherwise treat normally...
            WikiEventDelegate delegate = delegates.get( client );
            if( delegate == null ) {
                delegate = new WikiEventDelegate( client );
                delegates.put( client, delegate );
            }
            return delegate;
        }
    }


    // .........................................................................

    /**
     *  Inner delegating class that manages event listener addition and removal. Classes that generate events can obtain an instance of
     *  this class from the WikiEventManager and delegate responsibility to it. Interaction with this delegating class is done via the
     *  methods of the {@link WikiEventDelegate} API.
     *
     * @since 2.4.20
     */
    private static final class WikiEventDelegate {

        /*
         * Event listeners for this instance. The map's weak keys let an otherwise unreferenced listener be
         * garbage-collected; keys are compared with equals/hashCode, and iteration order is the hash order, not
         * the registration order. Boolean.TRUE is a sentinel; the value is never read. Not thread-safe on its
         * own: every access is made while synchronized on the map.
         */
        private final WeakHashMap< WikiEventListener, Boolean > m_listeners = new WeakHashMap<>();
        /** The client class of a preloaded delegate; {@code null} for a delegate made for a client object. */
        private final Class< ? > clientClass;

        /**
         *  Constructor for an WikiEventDelegateImpl, provided with the client Object it will service, or the Class
         *  of client, the latter when used to preload a future incoming delegate.
         */
        WikiEventDelegate( final Object client ) {
            clientClass = client instanceof Class< ? > clazz ? clazz : null;
        }

        /**
         *  Returns the class of the client-less delegate, null if this delegate is attached to a client Object.
         */
        Class< ? > getClientClass() {
            return clientClass;
        }

        /**
         *  Return an unmodifiable Set containing the WikiEventListeners of this WikiEventDelegateImpl. If there are no attached listeners,
         *  returns an empty Set rather than null.
         *
         * @return an unmodifiable Set containing this delegate's WikiEventListeners
         * @throws java.lang.UnsupportedOperationException  if any attempt is made to modify the Set
         */
        public Set< WikiEventListener > getWikiEventListeners() {
            synchronized( m_listeners ) {
                final TreeSet< WikiEventListener > set = new TreeSet<>( new WikiEventListenerComparator() );
                set.addAll( m_listeners.keySet() );
                return Collections.unmodifiableSet( set );
            }
        }

        /**
         *  Adds <tt>listener</tt> as a listener for events fired by the WikiEventDelegate.
         *
         * @param listener the WikiEventListener to be added
         * @return true if the listener was added (i.e., it was not already in the list and was added)
         */
        public boolean addWikiEventListener( final WikiEventListener listener ) {
            synchronized( m_listeners ) {
                return m_listeners.putIfAbsent( listener, Boolean.TRUE ) == null;
            }
        }

        /**
         *  Removes <tt>listener</tt> from the WikiEventDelegate.
         *
         * @param listener   the WikiEventListener to be removed
         * @return true if the listener was removed (i.e., it was actually in the list and was removed)
         */
        public boolean removeWikiEventListener( final WikiEventListener listener ) {
            synchronized( m_listeners ) {
                return m_listeners.remove( listener ) != null;
            }
        }

        /**
         *  Returns true if there are one or more listeners registered with this instance.
         */
        public boolean isListening() {
            synchronized( m_listeners ) {
                return !m_listeners.isEmpty();
            }
        }

        /**
         *  Notify all listeners having a registered interest in change events of the supplied WikiEvent.
         */
        public void fireEvent( final WikiEvent event ) {
            // Snapshot the listener set under the lock, then dispatch outside it, so a slow listener (or one that
            // re-enters the manager to add/remove a listener) does not block other threads on this delegate's lock.
            final List< WikiEventListener > snapshot;
            synchronized( m_listeners ) {
                if( m_listeners.isEmpty() ) {
                    return;
                }
                snapshot = new ArrayList<>( m_listeners.keySet() );
            }
            for( final WikiEventListener listener : snapshot ) {
                try {
                    listener.actionPerformed( event );
                } catch( final Throwable t ) { //NOPMD — listener-callback safety: one failing listener must not stop the others.
                    LOG.warn( "Listener {} threw on event {}: {}", listener, event, t.toString(), t );
                }
            }
        }
    }

    private static class WikiEventListenerComparator implements Comparator< WikiEventListener >, java.io.Serializable {
        private static final long serialVersionUID = 1L;

        // Called for every listener comparison, so keep it cheap.
        @Override
        public int compare( final WikiEventListener w0, final WikiEventListener w1 ) {
            if( w0.equals( w1 ) ) {
                return 0;
            }

            // Integer.compare, not subtraction: the difference of two hash codes overflows int and flips the sign.
            final int byHash = Integer.compare( w1.hashCode(), w0.hashCode() );
            if( byHash != 0 ) {
                return byHash;
            }
            // Distinct listeners can share a hash code; returning 0 would make the TreeSet drop one of them.
            return Integer.compare( System.identityHashCode( w1 ), System.identityHashCode( w0 ) );
        }
    }

}
