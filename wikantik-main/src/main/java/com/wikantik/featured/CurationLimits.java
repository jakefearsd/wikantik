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
package com.wikantik.featured;

import java.util.List;

/** Bounds on one curation write, so a stored list stays small enough to resolve on every selection. */
final class CurationLimits {

    static final int MAX_CURATED = 100;
    static final int MAX_TITLE = 200;
    static final int MAX_SUMMARY = 500;

    private CurationLimits() {}

    /** @throws IllegalArgumentException when the list or an override is over its bound */
    static void check( final List< CuratedEntry > curated ) {
        if ( curated.size() > MAX_CURATED ) {
            throw new IllegalArgumentException( "at most " + MAX_CURATED + " curated entries" );
        }
        for ( final CuratedEntry e : curated ) {
            if ( e.title() != null && e.title().length() > MAX_TITLE ) {
                throw new IllegalArgumentException( "a title override is at most " + MAX_TITLE + " characters" );
            }
            if ( e.summary() != null && e.summary().length() > MAX_SUMMARY ) {
                throw new IllegalArgumentException( "a summary override is at most " + MAX_SUMMARY + " characters" );
            }
        }
    }
}
