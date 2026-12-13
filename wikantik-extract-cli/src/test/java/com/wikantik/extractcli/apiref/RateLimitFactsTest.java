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

import com.wikantik.observability.RateLimitFilter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The numbers the generated page states are the ones the rate limit filter ships with. */
class RateLimitFactsTest {

    @Test
    void page_numbers_match_the_filter_defaults() {
        assertEquals( RateLimitFilter.DEFAULT_DEFAULT_PERCLIENT, RateLimitFacts.STANDARD_PER_CLIENT );
        assertEquals( RateLimitFilter.DEFAULT_EXPENSIVE_PERCLIENT, RateLimitFacts.EXPENSIVE_PER_CLIENT );
        assertEquals( RateLimitFilter.DEFAULT_EXPENSIVE_GLOBAL, RateLimitFacts.EXPENSIVE_GLOBAL );
        assertEquals( RateLimitFilter.DEFAULT_SESSION_PERCLIENT, RateLimitFacts.SESSION_PER_CLIENT );
        assertEquals( RateLimitFilter.DEFAULT_EXPENSIVE_PATHS, RateLimitFacts.EXPENSIVE_PATHS );
        assertEquals( RateLimitFilter.DEFAULT_SESSION_PATHS, RateLimitFacts.SESSION_PATHS );
    }
}
