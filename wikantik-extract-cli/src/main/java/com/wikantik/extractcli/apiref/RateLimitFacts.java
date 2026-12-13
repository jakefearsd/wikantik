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
package com.wikantik.extractcli.apiref;

/**
 * The shipped defaults of the public-surface rate limiter, as the generated page states them. They are copies of
 * the constants in {@code com.wikantik.observability.RateLimitFilter} (which this module does not depend on at
 * runtime); {@code RateLimitFactsTest} fails when the two drift apart.
 */
final class RateLimitFacts {

    /** Requests per second per client IP on the standard tier ({@code WIKANTIK_RATELIMIT_DEFAULT_PERCLIENT}). */
    static final int STANDARD_PER_CLIENT = 25;
    /** Requests per second per client IP on the expensive tier ({@code WIKANTIK_RATELIMIT_EXPENSIVE_PERCLIENT}). */
    static final int EXPENSIVE_PER_CLIENT = 3;
    /** Requests per second across all clients on the expensive tier ({@code WIKANTIK_RATELIMIT_EXPENSIVE_GLOBAL}). */
    static final int EXPENSIVE_GLOBAL = 10;
    /** Requests per second per client IP on the collaboration session bucket ({@code WIKANTIK_RATELIMIT_SESSION_PERCLIENT}). */
    static final int SESSION_PER_CLIENT = 100;
    /** Comma-separated path prefixes of the expensive tier ({@code WIKANTIK_RATELIMIT_EXPENSIVE_PATHS}). */
    static final String EXPENSIVE_PATHS = "/api/bundle,/api/search,/sparql";
    /** The session-bucket path prefix ({@code WIKANTIK_RATELIMIT_SESSION_PATHS}). */
    static final String SESSION_PATHS = "/api/collab/";

    private RateLimitFacts() {}
}
