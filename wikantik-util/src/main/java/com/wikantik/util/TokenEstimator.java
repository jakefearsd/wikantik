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

package com.wikantik.util;

/**
 * Heuristic token estimator (4 chars/token) shared by the chunker and the briefing
 * budget accounting so both sides of retrieval agree on size.
 */
public final class TokenEstimator {

    private TokenEstimator() {}

    /** Estimated tokens in {@code s}: its length in chars divided by four, rounded up; 0 for {@code null} or empty. */
    public static int estimate( final String s ) {
        return s == null || s.isEmpty() ? 0 : ( int )Math.ceil( s.length() / 4.0 );
    }
}
