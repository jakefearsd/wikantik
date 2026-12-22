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
package com.wikantik.ui.progress;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;


/**
 *  Manages progressing items.  In general this class is used whenever JSPWiki is doing something which may require a long time.
 *  In addition, this manager provides a JSON interface for finding remotely what the progress is.  The JSON object name is
 *  JSON_PROGRESSTRACKER = "{@value #JSON_PROGRESSTRACKER}".
 *
 *  <p>Thread-safe: the items are held in a concurrent map. The state and progress of an item are the item's own business.</p>
 *
 *  @since  2.6
 */
public class DefaultProgressManager implements ProgressManager {

    private final Map< String,ProgressItem > progressingTasks = new ConcurrentHashMap<>();

    private static final Logger LOG = LogManager.getLogger( DefaultProgressManager.class );

    /**
     *  Creates a new ProgressManager.
     */
    public DefaultProgressManager() {
    }

    /**
     *  You can use this to get an unique process identifier.
     *
     *  @return A new random value
     */
    @Override
    public String getNewProgressIdentifier()
    {
        return UUID.randomUUID().toString();
    }

    /**
     *  Call this method to get your ProgressItem into the ProgressManager queue. The ProgressItem will be moved to state STARTED.
     *
     *  @param pi ProgressItem to start
     *  @param id The progress identifier
     */
    @Override
    public void startProgress( final ProgressItem pi, final String id ) {
        LOG.debug( "Adding {} to progress queue", id );
        progressingTasks.put( id, pi );
        pi.setState( ProgressItem.STARTED );
    }

    /**
     *  Call this method to remove your ProgressItem from the queue (after which getProgress() will no longer find it.
     *  The ProgressItem will be moved to state STOPPED.
     *
     *  @param id The progress identifier
     */
    @Override
    public void stopProgress( final String id ) {
        LOG.debug( "Removed {} from progress queue", id );
        final ProgressItem pi = progressingTasks.remove( id );
        if( pi != null ) {
            pi.setState( ProgressItem.STOPPED );
        }
    }

    /**
     *  Get the progress in percents.
     *
     *  @param id The progress identifier.
     *  @return a value between 0 to 100 indicating the progress
     *  @throws IllegalArgumentException If no such progress item exists.
     */
    @Override
    public int getProgress( final String id ) throws IllegalArgumentException {
        final ProgressItem pi = progressingTasks.get( id );
        if( pi != null ) {
            return pi.getProgress();
        }

        throw new IllegalArgumentException( "No such id was found" );
    }

}
