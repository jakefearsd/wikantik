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

import org.apache.commons.lang3.StringUtils;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The per-topic, insertion-ordered, de-duplicating message store behind {@link WikiSession}'s message methods.
 * It is separate from {@link WikiSession} because it shares no state with the session's principals and status.
 *
 * <p>Invariant: topics are never null; a null message is stored as the empty string; reading an unknown or empty
 * topic yields an empty array.</p>
 */
final class SessionMessages {

    /** The topic used by the topic-less message methods. */
    static final String ALL = "*";

    private final Map< String, Set< String > > messages = new ConcurrentHashMap<>();

    void add( final String topic, final String message ) {
        if ( topic == null ) {
            throw new IllegalArgumentException( "addMessage: topic cannot be null." );
        }
        final Set< String > topicMessages = messages.computeIfAbsent( topic, k -> new LinkedHashSet<>() );
        topicMessages.add( StringUtils.defaultString( message ) );
    }

    void clear() {
        messages.clear();
    }

    void clear( final String topic ) {
        final Set< String > topicMessages = messages.get( topic );
        if ( topicMessages != null ) {
            topicMessages.clear();
        }
    }

    String[] get( final String topic ) {
        final Set< String > topicMessages = messages.get( topic );
        if( topicMessages == null || topicMessages.isEmpty()) {
            return new String[ 0 ];
        }
        return topicMessages.toArray( new String[0] );
    }
}
